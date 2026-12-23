package com.praxis.orbit.orchestrator

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType

enum class ActionRiskTier {
    READ_ONLY,
    REVERSIBLE_LOCAL,
    EXTERNAL_SIDE_EFFECT,
    DESTRUCTIVE_SENSITIVE
}

sealed class PolicyDecision {
    data object ApprovedForPrompt : PolicyDecision()
    data class NeedsClarification(val reason: String) : PolicyDecision()
    data class Denied(val reason: String) : PolicyDecision()
}

/**
 * Enforces Orbit's model-safety boundary:
 * SLM proposals are never executed directly; they must pass capability, argument,
 * risk-tier, and explicit user-approval checks.
 */
class PolicyEngine(
    private val capabilityRegistry: CapabilityRegistry = CapabilityRegistry()
) {
    fun classifyRiskTier(actionType: TaskActionType): ActionRiskTier {
        return when (actionType) {
            TaskActionType.TASK_ONLY -> ActionRiskTier.REVERSIBLE_LOCAL
            TaskActionType.ALARM,
            TaskActionType.CALENDAR_EVENT -> ActionRiskTier.EXTERNAL_SIDE_EFFECT
        }
    }

    /**
     * Validates proposal arguments before displaying an inline confirmation card to the user.
     * Does NOT grant execution approval.
     */
    fun validateForProposal(task: ExtractedTask): PolicyDecision {
        val spec = capabilityRegistry.getSpec(task.actionType)
            ?: return PolicyDecision.Denied("Unsupported capability: ${task.actionType}")

        if (!spec.isEnabled) {
            return PolicyDecision.Denied("${spec.displayName} is currently disabled.")
        }

        if (task.title.isBlank()) {
            return PolicyDecision.NeedsClarification("Task title is missing.")
        }

        if (task.durationMinutes != null && task.durationMinutes !in 1..1440) {
            return PolicyDecision.NeedsClarification("Duration must be between 1 and 1440 minutes.")
        }

        if (task.actionType == TaskActionType.ALARM && task.startTime.isNullOrBlank()) {
            return PolicyDecision.NeedsClarification("Alarm time is missing.")
        }

        if (task.actionType == TaskActionType.CALENDAR_EVENT && task.rawDateText.isNullOrBlank()) {
            return PolicyDecision.NeedsClarification("Calendar event date is missing.")
        }

        return PolicyDecision.ApprovedForPrompt
    }

    /**
     * Final pre-execution gate requiring explicit user approval for guarded capabilities.
     */
    fun evaluate(task: ExtractedTask, userApproved: Boolean): PolicyDecision {
        val preCheck = validateForProposal(task)
        if (preCheck !is PolicyDecision.ApprovedForPrompt) {
            return preCheck
        }

        val spec = capabilityRegistry.getSpec(task.actionType)
            ?: return PolicyDecision.Denied("Unsupported capability: ${task.actionType}")

        if (spec.requiresUserApproval && !userApproved) {
            return PolicyDecision.Denied("Explicit user approval is required before execution.")
        }

        return PolicyDecision.ApprovedForPrompt
    }
}
