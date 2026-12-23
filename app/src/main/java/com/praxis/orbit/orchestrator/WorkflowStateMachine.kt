package com.praxis.orbit.orchestrator

enum class WorkflowState {
    PROPOSED,
    VALIDATED,
    AWAITING_APPROVAL,
    EXECUTING,
    SUCCEEDED,
    FAILED,
    CANCELLED
}

/**
 * Deterministic workflow state machine for M8 agent orchestration.
 */
class WorkflowStateMachine(
    initialState: WorkflowState = WorkflowState.PROPOSED
) {
    var currentState: WorkflowState = initialState
        private set

    fun transitionTo(next: WorkflowState): Boolean {
        val allowed = when (currentState) {
            WorkflowState.PROPOSED -> next == WorkflowState.VALIDATED || next == WorkflowState.FAILED || next == WorkflowState.CANCELLED
            WorkflowState.VALIDATED -> next == WorkflowState.AWAITING_APPROVAL || next == WorkflowState.CANCELLED
            WorkflowState.AWAITING_APPROVAL -> next == WorkflowState.EXECUTING || next == WorkflowState.CANCELLED
            WorkflowState.EXECUTING -> next == WorkflowState.SUCCEEDED || next == WorkflowState.FAILED
            WorkflowState.SUCCEEDED, WorkflowState.FAILED, WorkflowState.CANCELLED -> false
        }
        if (allowed) {
            currentState = next
        }
        return allowed
    }
}
