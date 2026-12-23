package com.praxis.orbit.productivity

import com.praxis.orbit.data.FinanceTransactionEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LifeModeRoutineEngineTest {

    @Test
    fun `builds Office, Study, and Night briefs deterministically`() {
        val txs = listOf(
            FinanceTransactionEntity(
                merchantOrParty = "Swiggy",
                amountMinorUnits = 85000L,
                direction = "EXPENSE",
                status = "PAID",
                occurredAtEpochMs = 1000L
            ),
            FinanceTransactionEntity(
                merchantOrParty = "CA Verma",
                amountMinorUnits = 500000L,
                direction = "PAYABLE",
                status = "PENDING",
                occurredAtEpochMs = 2000L
            )
        )

        val office = LifeModeRoutineEngine.buildBrief(LifeModeType.OFFICE, txs, legalCount = 1)
        assertEquals("Launch Maps ↗", office.primaryActionLabel)
        assertTrue(office.summaryLines.first().contains("1 pending bill"))

        val study = LifeModeRoutineEngine.buildBrief(LifeModeType.STUDY, txs, preferredStudyHour = 20)
        assertEquals("Start 45m Focus", study.primaryActionLabel)
        assertTrue(study.summaryLines.first().contains("20:00"))

        val night = LifeModeRoutineEngine.buildBrief(LifeModeType.NIGHT, txs)
        assertEquals("Arm 6:30 AM Alarm", night.primaryActionLabel)
        assertTrue(night.summaryLines.first().contains("850"))
    }
}
