package com.praxis.orbit.productivity

import com.praxis.orbit.data.FinanceTransactionEntity
import com.praxis.orbit.data.LegalObligationEntity
import com.praxis.orbit.data.PersonEntity
import java.time.LocalDate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveNudgeEngineTest {

    @Test
    fun `builds prioritized 1-tap nudges for bills, birthdays, legal, and catchups`() {
        val today = LocalDate.of(2026, 12, 10)
        val nowMs = 1_700_000_000_000L
        val oldContactMs = nowMs - 120L * 86_400_000L

        val nudges = ProactiveNudgeEngine.buildFromSnapshot(
            transactions = listOf(
                FinanceTransactionEntity(
                    id = 1L,
                    merchantOrParty = "CA Verma",
                    amountMinorUnits = 500000L,
                    status = "PENDING",
                    dueDateIso = "2026-12-12",
                    occurredAtEpochMs = nowMs
                )
            ),
            people = listOf(
                PersonEntity(
                    id = 2L,
                    fullName = "Amit",
                    normalizedName = "amit",
                    birthdayMmDd = "12-13",
                    notes = "Likes black coffee",
                    updatedAtEpochMs = nowMs
                ),
                PersonEntity(
                    id = 3L,
                    fullName = "Rahul",
                    normalizedName = "rahul",
                    lastContactedEpochMs = oldContactMs,
                    updatedAtEpochMs = oldContactMs
                )
            ),
            legalObligations = listOf(
                LegalObligationEntity(
                    id = 4L,
                    title = "Rent Lease",
                    docType = "lease",
                    expiryOrDueDateIso = "2027-03-15",
                    summary = "11 month lease",
                    updatedAtEpochMs = nowMs
                )
            ),
            today = today,
            nowMs = nowMs
        )

        assertEquals(4, nudges.size)
        assertEquals(NudgeType.BILL_DUE, nudges[0].type)
        assertEquals("Mark Paid ✓", nudges[0].actionLabel)
        assertEquals(NudgeType.BIRTHDAY_SOON, nudges[1].type)
        assertEquals(NudgeType.LEGAL_DEADLINE, nudges[2].type)
        assertEquals(NudgeType.NEGLECTED_FRIEND, nudges[3].type)
        assertTrue(nudges[0].title.contains("CA Verma"))
    }
}
