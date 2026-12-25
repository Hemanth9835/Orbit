package com.praxis.orbit.orchestrator

import com.praxis.orbit.models.TaskActionType

data class CapabilitySpec(
    val actionType: TaskActionType,
    val displayName: String,
    val requiresUserApproval: Boolean = true,
    val isEnabled: Boolean = true
)

/**
 * Deterministic registry of Android & local capabilities Orbit is permitted to invoke.
 */
class CapabilityRegistry(
    specs: List<CapabilitySpec> = defaultSpecs()
) {
    private val registry = specs.associateBy { it.actionType }

    fun getSpec(actionType: TaskActionType): CapabilitySpec? = registry[actionType]

    companion object {
        fun defaultSpecs(): List<CapabilitySpec> = listOf(
            CapabilitySpec(TaskActionType.ALARM, "Clock / Alarm", requiresUserApproval = true),
            CapabilitySpec(TaskActionType.CALENDAR_EVENT, "Calendar Event", requiresUserApproval = true),
            CapabilitySpec(TaskActionType.TASK_ONLY, "Local Task / Note", requiresUserApproval = true)
        )
    }
}
