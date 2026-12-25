package com.praxis.orbit.orchestrator

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OrchestrationPolicyTest {

    private val registry = CapabilityRegistry()
    private val policyEngine = PolicyEngine(registry)

    @Test
    fun `denies execution without explicit user approval`() {
        val task = ExtractedTask(
            title = "Alarm",
            rawDateText = "today",
            startTime = "18:00",
            durationMinutes = null,
            priority = null,
            actionType = TaskActionType.ALARM
        )
        val decision = policyEngine.evaluate(task, userApproved = false)
        assertTrue(decision is PolicyDecision.Denied)
    }

    @Test
    fun `requests clarification when alarm time is missing`() {
        val task = ExtractedTask(
            title = "Alarm",
            rawDateText = "today",
            startTime = null,
            durationMinutes = null,
            priority = null,
            actionType = TaskActionType.ALARM
        )
        val decision = policyEngine.evaluate(task, userApproved = true)
        assertTrue(decision is PolicyDecision.NeedsClarification)
    }

    @Test
    fun `workflow state machine enforces valid transitions`() {
        val sm = WorkflowStateMachine()
        assertEquals(WorkflowState.PROPOSED, sm.currentState)
        assertFalse(sm.transitionTo(WorkflowState.EXECUTING))
        assertTrue(sm.transitionTo(WorkflowState.VALIDATED))
        assertTrue(sm.transitionTo(WorkflowState.AWAITING_APPROVAL))
        assertTrue(sm.transitionTo(WorkflowState.EXECUTING))
        assertTrue(sm.transitionTo(WorkflowState.SUCCEEDED))
        assertFalse(sm.transitionTo(WorkflowState.CANCELLED))
    }
}
