package com.praxis.orbit.orchestrator

import com.praxis.orbit.data.TaskEntity
import com.praxis.orbit.data.TaskRepository
import com.praxis.orbit.intelligence.DateTimeResolver
import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskResponse
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime

enum class ProposalStatus {
    PENDING,
    APPROVED,
    REJECTED,
    EXECUTED,
    FAILED
}

data class ProposedTaskAction(
    val index: Int,
    val task: ExtractedTask,
    val resolvedDate: LocalDate?,
    val resolvedStartTime: LocalTime?,
    val missingFields: List<String>,
    val conflicts: List<String>,
    val status: ProposalStatus = ProposalStatus.PENDING,
    val persistedId: Long? = null,
    val workflowState: WorkflowState = WorkflowState.PROPOSED,
    val policyNote: String? = null,
    val riskTier: ActionRiskTier = ActionRiskTier.EXTERNAL_SIDE_EFFECT,
    val actionId: String = java.util.UUID.randomUUID().toString()
) {
    val canLaunchCalendar: Boolean
        get() = task.actionType == TaskActionType.CALENDAR_EVENT &&
            resolvedDate != null &&
            resolvedStartTime != null &&
            workflowState != WorkflowState.FAILED

    val canLaunchAlarm: Boolean
        get() = task.actionType == TaskActionType.ALARM &&
            resolvedStartTime != null &&
            workflowState != WorkflowState.FAILED
}

/**
 * Security & execution boundary between untrusted SLM output and Android system actions.
 * Resolves dates deterministically, detects conflicts, and strictly enforces CapabilityRegistry +
 * PolicyEngine + WorkflowStateMachine transitions.
 */
class ActionOrchestrator(
    private val repository: TaskRepository? = null,
    private val capabilityRegistry: CapabilityRegistry = CapabilityRegistry(),
    private val policyEngine: PolicyEngine = PolicyEngine(capabilityRegistry),
    private val externalConflictChecker: (LocalDate, LocalTime, Int) -> List<String> = { _, _, _ -> emptyList() },
    private val clockNow: () -> ZonedDateTime = { ZonedDateTime.now(ZoneId.systemDefault()) }
) {

    suspend fun prepareProposals(response: TaskResponse): List<ProposedTaskAction> {
        val now = clockNow()
        val proposals = mutableListOf<ProposedTaskAction>()

        for ((index, task) in response.tasks.withIndex()) {
            proposals += buildProposal(
                index = index,
                task = task,
                rawHintText = response.rawInput,
                now = now
            )
        }
        return proposals
    }

    /**
     * Re-validates an edited proposal (e.g., after the user supplies a missing date/time inline).
     */
    suspend fun updateProposal(
        existing: ProposedTaskAction,
        newTitle: String,
        newRawDateText: String?,
        newStartTime: String?,
        newDurationMinutes: Int? = existing.task.durationMinutes
    ): ProposedTaskAction {
        val updatedTask = existing.task.copy(
            title = newTitle.trim().ifBlank { existing.task.title },
            rawDateText = newRawDateText?.trim()?.takeIf { it.isNotBlank() },
            startTime = newStartTime?.trim()?.takeIf { it.isNotBlank() },
            durationMinutes = newDurationMinutes
        )
        return buildProposal(
            index = existing.index,
            task = updatedTask,
            rawHintText = null,
            now = clockNow()
        ).copy(persistedId = existing.persistedId)
    }

    private suspend fun buildProposal(
        index: Int,
        task: ExtractedTask,
        rawHintText: String?,
        now: ZonedDateTime
    ): ProposedTaskAction {
        val sm = WorkflowStateMachine(WorkflowState.PROPOSED)
        val resolved = DateTimeResolver.resolve(
            rawDateText = task.rawDateText,
            startTimeText = task.startTime,
            now = now,
            requireDate = task.actionType != TaskActionType.ALARM,
            rawHintText = rawHintText
        )

        val policyDecision = policyEngine.validateForProposal(task)
        val policyNote = when (policyDecision) {
            is PolicyDecision.ApprovedForPrompt -> {
                sm.transitionTo(WorkflowState.VALIDATED)
                sm.transitionTo(WorkflowState.AWAITING_APPROVAL)
                null
            }
            is PolicyDecision.NeedsClarification -> policyDecision.reason
            is PolicyDecision.Denied -> {
                sm.transitionTo(WorkflowState.FAILED)
                policyDecision.reason
            }
        }

        // Only check calendar overlaps for scheduled calendar events / tasks (NOT alarms)
        val conflicts = if (task.actionType != TaskActionType.ALARM &&
            resolved.date != null &&
            resolved.startTime != null
        ) {
            detectConflicts(
                date = resolved.date,
                startTime = resolved.startTime,
                durationMinutes = task.durationMinutes ?: 30
            )
        } else {
            emptyList()
        }

        return ProposedTaskAction(
            index = index,
            task = task,
            resolvedDate = resolved.date,
            resolvedStartTime = resolved.startTime,
            missingFields = resolved.missingFields,
            conflicts = conflicts,
            workflowState = sm.currentState,
            policyNote = policyNote,
            riskTier = policyEngine.classifyRiskTier(task.actionType)
        )
    }

    fun evaluateExecutionGate(proposal: ProposedTaskAction, userApproved: Boolean): PolicyDecision {
        return policyEngine.evaluate(proposal.task, userApproved = userApproved)
    }

    suspend fun recordDecision(
        proposal: ProposedTaskAction,
        newStatus: ProposalStatus
    ): ProposedTaskAction {
        val sm = WorkflowStateMachine(proposal.workflowState)
        val allowed = when (newStatus) {
            ProposalStatus.APPROVED -> {
                if (sm.currentState == WorkflowState.PROPOSED) {
                    sm.transitionTo(WorkflowState.VALIDATED) &&
                        sm.transitionTo(WorkflowState.AWAITING_APPROVAL) &&
                        sm.transitionTo(WorkflowState.EXECUTING)
                } else {
                    sm.transitionTo(WorkflowState.EXECUTING)
                }
            }
            ProposalStatus.EXECUTED -> {
                val movedToExec = if (sm.currentState == WorkflowState.EXECUTING) {
                    true
                } else {
                    sm.transitionTo(WorkflowState.EXECUTING)
                }
                movedToExec && sm.transitionTo(WorkflowState.SUCCEEDED)
            }
            ProposalStatus.FAILED -> {
                if (sm.currentState == WorkflowState.EXECUTING) {
                    sm.transitionTo(WorkflowState.FAILED)
                } else {
                    sm.transitionTo(WorkflowState.FAILED)
                }
            }
            ProposalStatus.REJECTED -> sm.transitionTo(WorkflowState.CANCELLED)
            ProposalStatus.PENDING -> true
        }

        if (!allowed) {
            return proposal.copy(
                policyNote = "Blocked illegal state transition from ${proposal.workflowState} to $newStatus."
            )
        }

        val repo = repository ?: return proposal.copy(status = newStatus, workflowState = sm.currentState)
        val existingId = proposal.persistedId
        val savedId = if (existingId == null) {
            repo.saveTask(
                TaskEntity(
                    title = proposal.task.title,
                    dateIso = proposal.resolvedDate?.toString(),
                    startTime = proposal.resolvedStartTime?.toString(),
                    durationMinutes = proposal.task.durationMinutes,
                    actionType = proposal.task.actionType.name,
                    status = newStatus.name,
                    createdAtEpochMs = System.currentTimeMillis(),
                    conflictStatus = if (proposal.conflicts.isNotEmpty()) "CONFLICT" else "NONE"
                )
            )
        } else {
            repo.updateTaskStatus(existingId, newStatus.name)
            existingId
        }
        return proposal.copy(status = newStatus, persistedId = savedId, workflowState = sm.currentState)
    }

    suspend fun recordExecutionFailure(
        proposal: ProposedTaskAction,
        reason: String
    ): ProposedTaskAction {
        return recordDecision(proposal, ProposalStatus.FAILED).copy(policyNote = reason)
    }

    private suspend fun detectConflicts(
        date: LocalDate,
        startTime: LocalTime,
        durationMinutes: Int
    ): List<String> {
        val conflicts = mutableListOf<String>()
        val existing = repository?.getCommittedTasksForDate(date.toString()).orEmpty()
        val newStartMin = startTime.toSecondOfDay() / 60
        val newEndMin = newStartMin + durationMinutes.coerceAtLeast(1)

        for (item in existing) {
            val itemStart = item.startTime?.let { runCatching { LocalTime.parse(it) }.getOrNull() } ?: continue
            val itemStartMin = itemStart.toSecondOfDay() / 60
            val itemEndMin = itemStartMin + (item.durationMinutes ?: 30).coerceAtLeast(1)
            if (newStartMin < itemEndMin && itemStartMin < newEndMin) {
                conflicts += "Overlaps with \"${item.title}\" (${item.startTime})"
            }
        }
        conflicts += externalConflictChecker(date, startTime, durationMinutes)
        return conflicts.distinct()
    }
}
