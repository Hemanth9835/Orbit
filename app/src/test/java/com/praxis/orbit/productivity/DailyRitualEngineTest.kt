package com.praxis.orbit.productivity

import com.praxis.orbit.data.FinanceTransactionEntity
import com.praxis.orbit.data.LegalObligationEntity
import com.praxis.orbit.data.TaskEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DailyRitualEngineTest {

    @Test
    fun `builds Morning Lock-In before 3 PM and Nightly Closure after 3 PM`() {
        val txs = listOf(
            FinanceTransactionEntity(merchantOrParty = "Swiggy", amountMinorUnits = 85000L, direction = "EXPENSE", status = "PAID", occurredAtEpochMs = 1L),
            FinanceTransactionEntity(merchantOrParty = "CA", amountMinorUnits = 500000L, direction = "PAYABLE", status = "PENDING", occurredAtEpochMs = 2L)
        )
        val legal = listOf(
            LegalObligationEntity(title = "Rent Lease", docType = "lease", summary = "Renewal", updatedAtEpochMs = 1L)
        )
        val tasks = listOf(
            TaskEntity(title = "OS Ch 1", dateIso = "2026-12-10", startTime = "18:00", durationMinutes = 30, actionType = "TASK_ONLY", status = "PENDING", createdAtEpochMs = 1L)
        )

        val morning = DailyRitualEngine.buildForHour(8, txs, legal, tasks)
        assertEquals(RitualPhase.MORNING_LOCK_IN, morning.phase)
        assertEquals(3, morning.priorities.size)
        assertEquals("Lock In Today ✓", morning.ctaLabel)

        val night = DailyRitualEngine.buildForHour(22, txs, legal, tasks)
        assertEquals(RitualPhase.NIGHTLY_CLOSURE, night.phase)
        assertTrue(night.priorities.first().contains("850"))
        assertEquals("Arm 6:30 AM & Close Day ✓", night.ctaLabel)
    }
}
