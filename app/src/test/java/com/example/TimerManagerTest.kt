package com.example

import androidx.test.core.app.ApplicationProvider
import com.example.service.TimerManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class TimerManagerTest {
    @Test
    fun cancellingOnPublicationDoesNotRestartCountdown() = runTest {
        val manager = TimerManager(ApplicationProvider.getApplicationContext(), StandardTestDispatcher(testScheduler))
        try {
            val observer = launch(Dispatchers.Unconfined) {
                val timer = manager.activeTimers.first { it.isNotEmpty() }.single()
                assertTrue(manager.cancelTimer(timer.id))
            }
            manager.scheduleTimer(60, "Tea")
            observer.join()
            testScheduler.runCurrent()
            assertTrue(manager.activeTimers.value.isEmpty())
        } finally {
            manager.clearAll()
        }
    }
}
