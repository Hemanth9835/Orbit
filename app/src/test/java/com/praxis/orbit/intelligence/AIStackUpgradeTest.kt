package com.praxis.orbit.intelligence

import com.praxis.orbit.orchestrator.ActionOrchestrator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AIStackUpgradeTest {

    @Test
    fun `agent tool router dispatches to specialist domains`() {
        assertEquals(SpecialistRoute.FINANCE_SUMMARY, AgentToolRouter.route("How much did I spend this month?"))
        assertEquals(SpecialistRoute.FINANCE_LOG, AgentToolRouter.route("Paid ₹750 for dinner"))
        assertEquals(SpecialistRoute.PEOPLE_BIRTHDAYS, AgentToolRouter.route("Any upcoming birthdays?"))
        assertEquals(SpecialistRoute.PEOPLE_CATCHUP, AgentToolRouter.route("Who should I catch up with?"))
        assertEquals(SpecialistRoute.LEGAL_DEADLINES, AgentToolRouter.route("Check my legal deadlines"))
        assertEquals(SpecialistRoute.SCHEDULE_ACTION, AgentToolRouter.route("Set an alarm for 6 AM"))
    }

    @Test
    fun `faithfulness gate prevents hallucination on unknown factual vault question`() = runTest {
        val coordinator = OrbitChiefOfStaff(ActionOrchestrator())
        val result = coordinator.handleTurn(
            rawUserInput = "What is my passport number?",
            resolvedInputForAction = "What is my passport number?",
            slmEngine = MockSLMEngine()
        )
        assertTrue(result is ChiefOfStaffResult.ConversationReply)
        val reply = (result as ChiefOfStaffResult.ConversationReply).reply
        assertTrue(reply.contains("don't have a saved record", ignoreCase = true))
    }
}
