package com.praxis.orbit.personalization

import com.praxis.orbit.data.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class AdaptiveEmpathyEngineTest {

    @Test
    fun `proposes shrinking study block when 2+ pending items pile up`() {
        val tasks = listOf(
            TaskEntity(title = "OS Ch 1", dateIso = "2026-12-08", startTime = "18:00", durationMinutes = 60, actionType = "CALENDAR_EVENT", status = "PENDING", createdAtEpochMs = 1L),
            TaskEntity(title = "OS Ch 2", dateIso = "2026-12-09", startTime = "18:00", durationMinutes = 60, actionType = "CALENDAR_EVENT", status = "PENDING", createdAtEpochMs = 2L)
        )
        val suggestion = AdaptiveEmpathyEngine.evaluateWorkload(tasks, currentDailyMinutes = 60, todayIso = "2026-12-10")
        assertNotNull(suggestion)
        assertEquals(20, suggestion?.suggestedMinutes)
    }

    @Test
    fun `returns null when workload is already light`() {
        val suggestion = AdaptiveEmpathyEngine.evaluateWorkload(emptyList(), currentDailyMinutes = 60, todayIso = "2026-12-10")
        assertNull(suggestion)
    }
}
