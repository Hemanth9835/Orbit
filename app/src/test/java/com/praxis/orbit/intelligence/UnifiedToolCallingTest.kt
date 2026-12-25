package com.praxis.orbit.intelligence

import com.praxis.orbit.FakeBrainDao
import com.praxis.orbit.agents.PeopleAgent
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import com.praxis.orbit.orchestrator.ActionOrchestrator
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class UnifiedToolCallingTest {

    @Test
    fun `UnifiedToolParser parses think-wrapped JSON cleanly and rejects invalid JSON`() {
        val thinkOutput = """
            <think>User wants to track a person note.</think>
            {"tool":"save_person","args":{"name":"Neha","birthday_mmdd":"04-19"}}
        """.trimIndent()
        val parsed = UnifiedToolParser.parse(thinkOutput)
        assertNotNull(parsed)
        assertEquals(OrbitToolName.SAVE_PERSON, parsed?.tool)
        assertEquals("Neha", parsed?.arguments?.get("name"))
        assertEquals("04-19", parsed?.arguments?.get("birthday_mmdd"))

        assertNull(UnifiedToolParser.parse("Sure, I can help you with that!"))
    }

    @Test
    fun `ChiefOfStaff safely validates and dispatches SLM tool proposal into Brain v9`() = runTest {
        val brainDao = FakeBrainDao()
        val cos = OrbitChiefOfStaff(ActionOrchestrator(), brainDao = brainDao)

        val toolProposingEngine = object : SLMEngine {
            override val engineName = "FakeQwen3"
            override val isMock = true
            override suspend fun initialize() = true
            override suspend fun extractTasks(userInput: String) = TaskResponse(intent = TaskIntent.UNKNOWN, tasks = emptyList())
            override suspend fun proposeToolCall(userInput: String, currentDateTimeText: String): ToolCallProposal {
                return ToolCallProposal(
                    tool = OrbitToolName.SAVE_PERSON,
                    arguments = mapOf("name" to "Neha", "birthday_mmdd" to "04-19", "notes" to "Sister")
                )
            }
            override fun release() {}
        }

        val res = cos.handleTurn(
            rawUserInput = "Keep a note that Neha loves tulips",
            resolvedInputForAction = "Keep a note that Neha loves tulips",
            slmEngine = toolProposingEngine
        )
        assertTrue(res is ChiefOfStaffResult.ConversationReply)
        assertTrue((res as ChiefOfStaffResult.ConversationReply).reply.contains("Neha"))
        val recalled = PeopleAgent(brainDao).recallPerson("Neha")
        assertNotNull(recalled)
        assertTrue(recalled!!.contains("04-19"))
    }
}
