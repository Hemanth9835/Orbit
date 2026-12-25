package com.praxis.orbit.performance

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MemoryPressureMonitorTest {

    @Test
    fun `unloads idle model under low memory or low available RAM`() {
        assertTrue(MemoryPressureMonitor.shouldUnloadIdleModel(MemorySnapshot(400, 4096, false)))
        assertTrue(MemoryPressureMonitor.shouldUnloadIdleModel(MemorySnapshot(1024, 4096, true)))
        assertFalse(MemoryPressureMonitor.shouldUnloadIdleModel(MemorySnapshot(1200, 4096, false)))
    }
}
