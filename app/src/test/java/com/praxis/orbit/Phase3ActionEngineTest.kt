package com.praxis.orbit

import com.praxis.orbit.data.FinanceTransactionEntity
import com.praxis.orbit.data.TaskEntity
import com.praxis.orbit.execution.AlarmAdapter
import com.praxis.orbit.execution.CalendarAdapter
import com.praxis.orbit.execution.ExternalCalendarConflictReader
import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import com.praxis.orbit.orchestrator.ActionOrchestrator
import com.praxis.orbit.orchestrator.ActionRiskTier
import com.praxis.orbit.orchestrator.PolicyDecision
import com.praxis.orbit.orchestrator.PolicyEngine
import com.praxis.orbit.orchestrator.ProposalStatus
import com.praxis.orbit.orchestrator.WorkflowState
import com.praxis.orbit.personalization.AdaptiveEmpathyEngine
import com.praxis.orbit.productivity.DailyRitualEngine
import com.praxis.orbit.productivity.TaskReminderScheduler
import com.praxis.orbit.retrieval.PhoneContactFinder
import com.praxis.orbit.voice.VoiceResponseFormatter
import com.praxis.orbit.voice.VoiceTranscriptNormalizer
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset
import java.time.ZonedDateTime

/**
 * End-to-end Phase 3 verification suite covering:
 * - Real PolicyEngine (risk tiers, calendar date validation, duration bounds, execution approval gate)
 * - Enforced WorkflowStateMachine + ActionOrchestrator inline editing + execution failure state
 * - Future-dated AlarmAdapter detection, UTC All-Day CalendarAdapter bounds, strict overlap math
 * - Date-only TaskReminderScheduler (09:00 next day instead of 15 min), PhoneContactFinder sanitizer
 * - AdaptiveEmpathyEngine & DailyRitualEngine APPROVED task status + paid-bill spend fix
 * - VoiceResponseFormatter multi-task summary & VoiceTranscriptNormalizer past-tense Hindi "kal"
 */
class Phase3ActionEngineTest {

    @Test
    fun `PolicyEngine enforces calendar date, duration bounds, risk tiers, and approval gate`() {
        val engine = PolicyEngine()

        assertEquals(ActionRiskTier.REVERSIBLE_LOCAL, engine.classifyRiskTier(TaskActionType.TASK_ONLY))
        assertEquals(ActionRiskTier.EXTERNAL_SIDE_EFFECT, engine.classifyRiskTier(TaskActionType.ALARM))

        val missingDateEvent = ExtractedTask(
            title = "Dentist",
            rawDateText = null,
            startTime = "13:00",
            durationMinutes = 30,
            priority = null,
            actionType = TaskActionType.CALENDAR_EVENT
        )
        assertTrue(engine.validateForProposal(missingDateEvent) is PolicyDecision.NeedsClarification)

        val badDuration = missingDateEvent.copy(rawDateText = "tomorrow", durationMinutes = 9999)
        assertTrue(engine.validateForProposal(badDuration) is PolicyDecision.NeedsClarification)

        val validEvent = missingDateEvent.copy(rawDateText = "tomorrow", durationMinutes = 45)
        assertTrue(engine.validateForProposal(validEvent) is PolicyDecision.ApprovedForPrompt)
        assertTrue(engine.evaluate(validEvent, userApproved = false) is PolicyDecision.Denied)
        assertTrue(engine.evaluate(validEvent, userApproved = true) is PolicyDecision.ApprovedForPrompt)
    }

    @Test
    fun `ActionOrchestrator supports inline proposal editing and transitions failures to FAILED`() = runTest {
        val now = ZonedDateTime.of(2026, 12, 1, 10, 0, 0, 0, ZoneId.of("Asia/Kolkata"))
        val orchestrator = ActionOrchestrator(clockNow = { now })

        val response = TaskResponse(
            intent = TaskIntent.CREATE_PLAN,
            tasks = listOf(
                ExtractedTask(
                    title = "Meeting",
                    rawDateText = null,
                    startTime = "13:00",
                    durationMinutes = 30,
                    priority = null,
                    actionType = TaskActionType.CALENDAR_EVENT
                )
            ),
            rawInput = "Meeting at 1 PM"
        )

        val initial = orchestrator.prepareProposals(response).first()
        assertEquals(WorkflowState.PROPOSED, initial.workflowState)
        assertNotNull(initial.policyNote)

        // Inline edit supplies missing date -> re-validates into AWAITING_APPROVAL
        val edited = orchestrator.updateProposal(
            existing = initial,
            newTitle = "Client Sync",
            newRawDateText = "12 December",
            newStartTime = "13:00"
        )
        assertEquals("Client Sync", edited.task.title)
        assertEquals(LocalDate.of(2026, 12, 12), edited.resolvedDate)
        assertEquals(WorkflowState.AWAITING_APPROVAL, edited.workflowState)
        assertTrue(edited.canLaunchCalendar)

        // Execution failure must transition cleanly to FAILED (never stuck in EXECUTING)
        val approved = orchestrator.recordDecision(edited, ProposalStatus.APPROVED)
        assertEquals(WorkflowState.EXECUTING, approved.workflowState)
        val failed = orchestrator.recordExecutionFailure(approved, "No Calendar app found.")
        assertEquals(WorkflowState.FAILED, failed.workflowState)
        assertEquals(ProposalStatus.FAILED, failed.status)
        assertEquals("No Calendar app found.", failed.policyNote)
    }

    @Test
    fun `AlarmAdapter correctly identifies today, tomorrow, and future dates`() = runTest {
        val today = LocalDate.of(2026, 12, 1)
        val orchestrator = ActionOrchestrator(
            clockNow = { ZonedDateTime.of(today, LocalTime.of(9, 0), ZoneOffset.UTC) }
        )

        val todayProposal = orchestrator.prepareProposals(
            TaskResponse(
                intent = TaskIntent.SET_REMINDER,
                tasks = listOf(ExtractedTask(title = "Test", rawDateText = "today", startTime = "18:00", actionType = TaskActionType.ALARM)),
                rawInput = "set an alarm for today at 6 PM"
            )
        ).first()
        assertFalse(AlarmAdapter.isFutureDatedAlarm(todayProposal, today))

        val tomorrowProposal = orchestrator.prepareProposals(
            TaskResponse(
                intent = TaskIntent.SET_REMINDER,
                tasks = listOf(ExtractedTask(title = "Test", rawDateText = "tomorrow", startTime = "18:00", actionType = TaskActionType.ALARM)),
                rawInput = "set an alarm for tomorrow at 6 PM"
            )
        ).first()
        assertTrue(AlarmAdapter.isFutureDatedAlarm(tomorrowProposal, today))

        val futureProposal = orchestrator.prepareProposals(
            TaskResponse(
                intent = TaskIntent.SET_REMINDER,
                tasks = listOf(ExtractedTask(title = "Test", rawDateText = "7th December", startTime = "18:00", actionType = TaskActionType.ALARM)),
                rawInput = "set an alarm for 6 PM on 7th December"
            )
        ).first()
        assertTrue(AlarmAdapter.isFutureDatedAlarm(futureProposal, today))
    }

    @Test
    fun `TaskReminderScheduler computes correct delay for tomorrow at 18_00`() {
        val now = ZonedDateTime.of(2026, 12, 1, 9, 0, 0, 0, ZoneId.systemDefault())
        val tomorrow = LocalDate.of(2026, 12, 2)
        val targetTime = LocalTime.of(18, 0)

        val delayMinutes = TaskReminderScheduler.computeDelayMinutes(
            targetDate = tomorrow,
            targetTime = targetTime,
            now = now
        )
        assertEquals(33L * 60L, delayMinutes)
    }

    @Test
    fun `AlarmAdapter detects future dates, CalendarAdapter uses UTC all-day bounds, and conflict reader excludes adjacent slots`() = runTest {
        val today = LocalDate.of(2026, 12, 1)
        val orchestrator = ActionOrchestrator(
            clockNow = { ZonedDateTime.of(today, LocalTime.of(9, 0), ZoneOffset.UTC) }
        )
        val futureProposal = orchestrator.prepareProposals(
            TaskResponse(
                intent = TaskIntent.SET_REMINDER,
                tasks = listOf(
                    ExtractedTask(
                        title = "Flight check-in",
                        rawDateText = "7th December",
                        startTime = "18:00",
                        durationMinutes = null,
                        priority = null,
                        actionType = TaskActionType.ALARM
                    )
                ),
                rawInput = "set an alarm for 6:00 p.m. on 7th December"
            )
        ).first()

        assertTrue(AlarmAdapter.isFutureDatedAlarm(futureProposal, today))

        // UTC midnight bounds for 2026-12-12
        val (startUtc, endUtc) = CalendarAdapter.computeAllDayUtcBounds(LocalDate.of(2026, 12, 12))
        assertEquals(86_400_000L, endUtc - startUtc)
        assertEquals(
            LocalDate.of(2026, 12, 12).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli(),
            startUtc
        )

        // Adjacent 12:00-13:00 and 13:00-14:00 MUST NOT overlap
        assertFalse(ExternalCalendarConflictReader.intervalsStrictlyOverlap(1000L, 2000L, 2000L, 3000L))
        assertTrue(ExternalCalendarConflictReader.intervalsStrictlyOverlap(1000L, 2500L, 2000L, 3000L))
    }

    @Test
    fun `TaskReminderScheduler schedules date-only reminders for 09_00 next day and PhoneContactFinder strips possessives`() {
        val now = ZonedDateTime.of(2026, 12, 1, 20, 0, 0, 0, ZoneOffset.UTC)
        val delayMin = TaskReminderScheduler.computeDelayMinutes(
            targetDate = LocalDate.of(2026, 12, 2),
            targetTime = null,
            now = now
        )
        // 20:00 Dec 1 -> 09:00 Dec 2 = 13 hours = 780 minutes (NOT 15 minutes!)
        assertEquals(780L, delayMin)

        assertEquals("rahul", PhoneContactFinder.extractContactKeyword("Find Rahul's phone number"))
        assertEquals("dad", PhoneContactFinder.extractContactKeyword("Please call Dad"))
    }

    @Test
    fun `AdaptiveEmpathyEngine and DailyRitualEngine recognize APPROVED tasks and paid bills`() {
        val tasks = listOf(
            TaskEntity(title = "Task 1", dateIso = "2026-12-01", startTime = "10:00", durationMinutes = 30, actionType = "TASK_ONLY", status = "APPROVED", createdAtEpochMs = 1L),
            TaskEntity(title = "Task 2", dateIso = "2026-12-01", startTime = "11:00", durationMinutes = 30, actionType = "TASK_ONLY", status = "APPROVED", createdAtEpochMs = 2L)
        )
        val empathy = AdaptiveEmpathyEngine.evaluateWorkload(tasks, currentDailyMinutes = 60, todayIso = "2026-12-01")
        assertNotNull(empathy)
        assertEquals(20, empathy!!.suggestedMinutes)

        val paidPayable = FinanceTransactionEntity(
            merchantOrParty = "BESCOM",
            amountMinorUnits = 150000L,
            direction = "PAYABLE",
            status = "PAID",
            occurredAtEpochMs = 100L
        )
        val nightCard = DailyRitualEngine.buildForHour(21, listOf(paidPayable), emptyList(), tasks)
        assertTrue(nightCard.priorities.any { it.contains("1500") })
        assertTrue(nightCard.priorities.any { it.contains("2 open task") })
    }

    @Test
    fun `VoiceResponseFormatter summarizes multi-task proposals and VoiceTranscriptNormalizer handles past-tense kal`() {
        val multi = TaskResponse(
            intent = TaskIntent.CREATE_PLAN,
            tasks = listOf(
                ExtractedTask("Alarm", "today", "08:30", null, null, TaskActionType.ALARM),
                ExtractedTask("Dentist", "tomorrow", "15:00", 30, null, TaskActionType.CALENDAR_EVENT)
            ),
            rawInput = "set alarm 8:30 and schedule dentist tomorrow 3 pm"
        )
        val spoken = VoiceResponseFormatter.formatSpokenSummary(multi)
        assertTrue(spoken.contains("2 actions"))
        assertTrue(spoken.contains("08:30"))
        assertTrue(spoken.contains("Dentist"))

        assertEquals("yesterday maine ₹500 paid", VoiceTranscriptNormalizer.normalize("kal maine rupees 500 paid"))
        assertEquals("set alarm for 6:00 pm tomorrow", VoiceTranscriptNormalizer.normalize("set alarm for 6:00 p.m. kal"))
    }
}
