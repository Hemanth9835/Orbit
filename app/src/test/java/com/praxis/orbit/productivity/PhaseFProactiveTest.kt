package com.praxis.orbit.productivity

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PhaseFProactiveTest {

    @Test
    fun `formats privacy-safe daily briefing summary`() {
        assertNull(ProactiveBriefingWorker.formatBriefingNotification(0, 0, 0, 0))
        assertEquals(
            "You have 1 upcoming birthday(s), 2 pending bill(s).",
            ProactiveBriefingWorker.formatBriefingNotification(1, 0, 2, 0)
        )
    }
}
