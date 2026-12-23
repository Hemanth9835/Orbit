package com.praxis.orbit.ui

import com.praxis.orbit.retrieval.TemporalScheduleEntry
import com.praxis.orbit.retrieval.TemporalStatus
import com.praxis.orbit.vault.VaultSafeShareHelper
import com.praxis.orbit.vault.VaultSearchHit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class LivingSurfaceTest {

    @Test
    fun naturalShareDetailsOmitsSensitiveIdsWithoutAnyRedactedOrMaskMarkers() {
        val hit = VaultSearchHit(
            entityId = "rc1",
            title = "Scan_9981.jpg",
            displayTitle = "Bike RC",
            category = "Vehicle RC",
            snippet = "MH 12 AB 4821",
            highlights = listOf(
                "Vehicle No" to "MH 12 AB 4821",
                "Valid Till" to "14 Jan 2027",
                "PAN" to "ABCDE1234F",
                "Aadhaar" to "1234 5678 9012",
                "Phone" to "9876543210",
                "Password" to "secret123"
            ),
            score = 0.95
        )
        val out = VaultSafeShareHelper.buildNaturalShareDetails(hit)
        assertTrue(out.contains("Bike RC"))
        assertTrue(out.contains("Vehicle No: MH 12 AB 4821"))
        assertTrue(out.contains("Valid Till: 14 Jan 2027"))
        assertFalse(out.contains("ABCDE1234F"))
        assertFalse(out.contains("1234 5678 9012"))
        assertFalse(out.contains("9876543210"))
        assertFalse(out.contains("secret123"))
        assertFalse(out.contains("["))
        assertFalse(out.contains("REDACTED", ignoreCase = true))
        assertFalse(out.contains("mask", ignoreCase = true))
        assertFalse(out.contains("orbit", ignoreCase = true))
    }

    @Test
    fun laterSlotsSkipBusyHoursAndAvoidHardcodedTonight() {
        val now = LocalTime.of(13, 0)
        val busyAt4 = TemporalScheduleEntry(
            title = "Team call",
            startTime = LocalTime.of(16, 0),
            endTime = LocalTime.of(17, 0),
            startLabel = "4:00 PM",
            endLabel = "5:00 PM",
            status = TemporalStatus.UPCOMING,
            sourceKind = "Ledger"
        )
        val slots = computeLaterSlotLabels(now, listOf(busyAt4))
        assertEquals("In 1 hour", slots[0])
        assertEquals("5 PM", slots[1])
        assertEquals("Say a time", slots[2])
        assertFalse(slots.any { it.equals("Tonight", ignoreCase = true) })
    }

    @Test
    fun resolveLaterSlotTimeAndClockTimelineWorkCleanly() {
        val now = LocalTime.of(14, 15)
        val (plus1, off1) = resolveLaterSlotTime("In 1 hour", now)
        assertEquals(15, plus1.hour)
        assertEquals(15, plus1.minute)
        assertEquals(0, off1)

        val (tom, offTom) = resolveLaterSlotTime("Tomorrow 10 AM", now)
        assertEquals(10, tom.hour)
        assertEquals(1, offTom)

        val entries = listOf(
            TemporalScheduleEntry("Standup", LocalTime.of(9, 0), LocalTime.of(9, 30), "9:00 AM", "9:30 AM", TemporalStatus.DONE, "Ledger"),
            TemporalScheduleEntry("Latency block", LocalTime.of(14, 0), LocalTime.of(16, 0), "2:00 PM", "4:00 PM", TemporalStatus.UPCOMING, "Ledger")
        )
        val pill = buildClockTimelinePill(entries)
        assertEquals(2, pill.rows.size)
        assertTrue(pill.rows[0].isDone)
        assertFalse(pill.rows[1].isDone)
    }
}
