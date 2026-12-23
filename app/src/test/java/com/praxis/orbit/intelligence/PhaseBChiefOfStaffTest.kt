package com.praxis.orbit.intelligence

import com.praxis.orbit.orchestrator.ActionOrchestrator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PhaseBChiefOfStaffTest {

    private val coordinator = OrbitChiefOfStaff(ActionOrchestrator())

    @Test
    fun `classifies open questions and greetings as CONVERSATION`() {
        assertEquals(ChiefOfStaffTurnMode.CONVERSATION, coordinator.classifyTurn("What gift did I buy Amit?"))
        assertEquals(ChiefOfStaffTurnMode.CONVERSATION, coordinator.classifyTurn("hello"))
        assertEquals(ChiefOfStaffTurnMode.ACTION, coordinator.classifyTurn("Set an alarm for 6 PM"))
        assertEquals(ChiefOfStaffTurnMode.ACTION, coordinator.classifyTurn("Schedule dentist tomorrow at 3 PM"))
    }

    @Test
    fun `output parser repairs markdown fences and trailing commas`() {
        val noisy = """
            ```json
            {"schema_version":"1.0","intent":"set_reminder","tasks":[{"title":"Alarm","raw_date_text":"today","start_time":"18:00","action_type":"alarm",}],}
            ```
        """.trimIndent()
        val parsed = OutputParser.parse(noisy, "Set alarm 6 PM")
        assertTrue(parsed is OutputParseResult.Valid)
    }

    @Test
    fun `conversation mode routes to converse without forcing JSON`() = runTest {
        val result = coordinator.handleTurn(
            rawUserInput = "What is my Wi-Fi password?",
            resolvedInputForAction = "What is my Wi-Fi password?",
            slmEngine = MockSLMEngine()
        )
        assertTrue(result is ChiefOfStaffResult.ConversationReply)
    }
}
