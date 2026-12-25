package com.praxis.orbit.retrieval

import com.praxis.orbit.call.OrbitCallController
import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.PhoneActionDispatcher
import com.praxis.orbit.input.AsrGerGate
import com.praxis.orbit.memory.LedgerCommitment
import com.praxis.orbit.memory.PersonalMemoryLedger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalTime

class ScheduleTemporalIntelligenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `complete schedule and remaining schedule clearly distinguish done vs upcoming in chronological order`() {
        val commitments = listOf(
            LedgerCommitment("Reminder", "6:00 PM", "Send RC and insurance papers", dateLabel = "Today"),
            LedgerCommitment("Reminder", "12:00 PM", "Meeting with teammates for improving Orbit", dateLabel = "Today"),
            LedgerCommitment("Reminder", "8:00 PM", "Call Mredhul", dateLabel = "Today")
        )
        val now1238 = LocalTime.of(12, 38)
        val entries = ScheduleTemporalEngine.buildTemporalEntries(
            events = emptyList(),
            commitments = commitments,
            dayOffset = 0L,
            nowTime = now1238
        )

        // Strictly chronological: 12:00 PM -> 6:00 PM -> 8:00 PM
        assertEquals(listOf("12:00 PM", "6:00 PM", "8:00 PM"), entries.map { it.startLabel })
        assertEquals(TemporalStatus.DONE, entries[0].status)
        assertEquals(TemporalStatus.UPCOMING, entries[1].status)
        assertEquals(TemporalStatus.UPCOMING, entries[2].status)

        val fullReply = ScheduleTemporalEngine.formatSpokenScheduleAnswer(
            utterance = "Give me the complete schedule for the day",
            entries = entries,
            dayOffset = 0L,
            nowTime = now1238
        )
        assertTrue("Expected Already done section: $fullReply", fullReply.contains("Already done: 12:00 PM"))
        assertTrue("Expected Still coming up section: $fullReply", fullReply.contains("Still coming up: 6:00 PM"))
        assertTrue("Expected 8:00 PM Call Mredhul: $fullReply", fullReply.contains("8:00 PM Call Mredhul"))

        val leftReply = ScheduleTemporalEngine.formatSpokenScheduleAnswer(
            utterance = "What all schedule is still left for today?",
            entries = entries,
            dayOffset = 0L,
            nowTime = now1238
        )
        assertTrue("Expected Still left today first: $leftReply", leftReply.indexOf("Still left today:") < leftReply.indexOf("Already done:"))
        assertTrue(leftReply.contains("6:00 PM Send RC and insurance papers; 8:00 PM Call Mredhul"))
    }

    @Test
    fun `free time dinner query returns open windows and never hijacks to phone dialer on word now`() {
        val contacts = listOf(
            ContactMatch("Priyanshu", "+919999999991"),
            ContactMatch("Gangama Tvs", "+919999999992")
        )
        assertNull(
            "Casual 'as of now' free-time query must not open Dialer",
            PhoneActionDispatcher.parseAction(
                "okay as of now I have no such plans for dinner could you just check me my free time so that I can have a dinner peacefully",
                contacts
            )
        )
        assertNull(
            "Casual 'right now' sentence must not open Dialer",
            PhoneActionDispatcher.parseAction(
                "no I am going to for the meeting right now with my friends",
                contacts
            )
        )

        assertEquals(
            PhoneQueryKind.SCHEDULE_LOOKUP,
            PhoneContextQueryEngine.classifyQuery("could you just check me my free time so that I can have a dinner peacefully")
        )

        val commitments = listOf(
            LedgerCommitment("Reminder", "12:00 PM", "Meeting with teammates", dateLabel = "Today"),
            LedgerCommitment("Reminder", "6:00 PM", "Send RC papers", dateLabel = "Today"),
            LedgerCommitment("Reminder", "8:00 PM", "Call Mredhul", dateLabel = "Today")
        )
        val now1238 = LocalTime.of(12, 38)
        val entries = ScheduleTemporalEngine.buildTemporalEntries(emptyList(), commitments, 0L, now1238)
        val freeReply = ScheduleTemporalEngine.formatSpokenScheduleAnswer(
            utterance = "check my free time to plan a dinner",
            entries = entries,
            dayOffset = 0L,
            nowTime = now1238
        )
        assertTrue("Expected free window before 6 PM: $freeReply", freeReply.contains("6:00 PM"))
        assertTrue("Expected dinner recommendation: $freeReply", freeReply.contains("For dinner"))
    }

    @Test
    fun `marking an in-progress meeting done early flips ledger grounding tag to DONE immediately`() {
        val ledger = PersonalMemoryLedger(tempFolder.newFile("temporal_ledger.json"), eagerLoad = true)
        ledger.recordCommitment("Reminder", "12:00 PM", "Meeting with teammates", dateLabel = "Today")
        ledger.recordCommitment("Reminder", "6:00 PM", "Send RC papers", dateLabel = "Today")

        val at1210 = LocalTime.of(12, 10)
        val before = ledger.formatCommitmentsOnlyBlock(nowTime = at1210)
        assertTrue("At 12:10 PM, 12:00 PM meeting should be IN PROGRESS: $before", before.contains("[IN PROGRESS]"))
        assertTrue("At 12:10 PM, 6:00 PM reminder should be UPCOMING: $before", before.contains("[UPCOMING]"))

        assertTrue(OrbitCallController.isMarkDoneUtterance("I am done with the 12:00 meeting"))
        val marked = ledger.markCommitmentCompleted(query = "done with the 12:00 meeting", timeLabel = "12:00 PM")
        assertTrue(marked != null && marked.completed)

        val after = ledger.formatCommitmentsOnlyBlock(nowTime = at1210)
        assertTrue("After marking done, meeting must be [DONE]: $after", after.contains("[DONE]"))
    }

    @Test
    fun `GER context block stays empty when triggers and phonetic hints are both empty`() {
        val gate = AsrGerGate.assess(
            primaryText = "so when we can plan dinner then",
            alternatives = listOf("so when we can plan dinner then", "when we can plan dinner then"),
            confidence = null,
            phoneticHints = emptyList()
        )
        assertFalse(gate.shouldBypassBlindFastAction)
        assertEquals("", gate.buildGerContextBlock())
    }
}
