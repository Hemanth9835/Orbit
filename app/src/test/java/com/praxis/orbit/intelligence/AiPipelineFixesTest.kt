package com.praxis.orbit.intelligence

import com.praxis.orbit.data.ConversationMessageEntity
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.orchestrator.ActionOrchestrator
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class AiPipelineFixesTest {

    @Test
    fun `3 PM never collapses to 03_00 in DateTimeResolver or OutputParser`() {
        val fixed = DateTimeResolver.resolve(
            rawDateText = "tomorrow",
            startTimeText = "03:00",
            now = ZonedDateTime.of(2026, 12, 10, 14, 0, 0, 0, ZoneId.of("UTC")),
            requireDate = true,
            rawHintText = "meet Rahul tomorrow at 3 PM"
        )
        assertEquals(LocalTime.of(15, 0), fixed.startTime)

        val jsonWithAmPmBug = """{"schema_version":"1.0","intent":"create_plan","tasks":[{"title":"Meet Rahul","raw_date_text":"tomorrow","start_time":"03:00","duration_minutes":null,"priority":null,"action_type":"calendar_event"}]}"""
        val parsed = OutputParser.parse(jsonWithAmPmBug, "meet Rahul tomorrow at 3 PM")
        assertTrue(parsed is OutputParseResult.Valid)
        val response = (parsed as OutputParseResult.Valid).response
        assertEquals("15:00", response.tasks.first().startTime)
    }

    @Test
    fun `alarms do not flag Date as missing field`() = runTest {
        val orchestrator = ActionOrchestrator(
            clockNow = { ZonedDateTime.of(2026, 12, 10, 8, 0, 0, 0, ZoneId.of("UTC")) }
        )
        val parsed = FastIntentRouter.routeOrNull("set an alarm for 8:30 AM")
        assertNotNull(parsed)
        val proposals = orchestrator.prepareProposals(parsed!!)
        assertEquals(1, proposals.size)
        assertEquals(TaskActionType.ALARM, proposals.first().task.actionType)
        assertEquals(LocalTime.of(8, 30), proposals.first().resolvedStartTime)
        assertTrue(proposals.first().missingFields.isEmpty())
    }

    @Test
    fun `remind me to call Advocate Verma routes as reminder task instead of legal deadlock`() {
        val route = AgentToolRouter.route("Remind me to call Advocate Verma at 11 AM")
        assertEquals(SpecialistRoute.SCHEDULE_ACTION, route)

        val fast = FastIntentRouter.routeOrNull("Remind me to call Advocate Verma at 11 AM")
        assertNotNull(fast)
        assertEquals(TaskActionType.TASK_ONLY, fast!!.tasks.first().actionType)
        assertEquals("Call Advocate Verma", fast.tasks.first().title)
        assertEquals("11:00", fast.tasks.first().startTime)
    }

    @Test
    fun `meet Rahul tomorrow at 3 PM hits fast path as calendar_event at 15_00`() {
        val fast = FastIntentRouter.routeOrNull("meet Rahul tomorrow at 3 PM")
        assertNotNull(fast)
        assertEquals(TaskActionType.CALENDAR_EVENT, fast!!.tasks.first().actionType)
        assertEquals("tomorrow", fast.tasks.first().rawDateText)
        assertEquals("15:00", fast.tasks.first().startTime)
    }

    @Test
    fun `compound commands split cleanly into multiple clauses`() {
        val clauses = AgentToolRouter.splitCompoundClauses(
            "Remind me to call Advocate Verma at 11 AM and set an alarm for 8:30 AM"
        )
        assertEquals(2, clauses.size)
        assertEquals("Remind me to call Advocate Verma at 11 AM", clauses[0])
        assertEquals("set an alarm for 8:30 AM", clauses[1])
    }

    @Test
    fun `context manager resolves pronouns and multi-word follow-ups`() {
        val cm = ContextManager()
        val history = listOf(
            ConversationMessageEntity(
                sessionId = "s",
                role = "assistant",
                content = "Meet Rahul set for tomorrow at 15:00",
                timestampEpochMs = 200L
            ),
            ConversationMessageEntity(
                sessionId = "s",
                role = "user",
                content = "Meet Rahul tomorrow at 3 PM",
                timestampEpochMs = 100L
            )
        )
        assertTrue(cm.isLikelyFollowUp("Actually make that 5 PM instead"))
        val resolved = cm.resolveInputWithContext("Actually make that 5 PM instead", history)
        assertTrue(resolved.contains("Meet Rahul tomorrow at 3 PM"))
        assertTrue(resolved.contains("Actually make that 5 PM instead"))
    }

    @Test
    fun `chief of staff extracts real person and merchant names instead of hardcoded defaults`() {
        val cos = OrbitChiefOfStaff(ActionOrchestrator())
        assertEquals("Rohan", cos.extractPersonName("Bought a watch for Rohan on his birthday"))
        assertFalse(cos.extractMerchantOrParty("Paid ₹850 for dinner with Rohan") == "Expense")
    }
}
