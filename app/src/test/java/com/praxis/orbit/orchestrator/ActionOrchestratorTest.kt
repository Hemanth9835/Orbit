package com.praxis.orbit.orchestrator

import com.praxis.orbit.data.TaskEntity
import com.praxis.orbit.data.TaskRepository
import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class ActionOrchestratorTest {

    private class FakeTaskRepository : TaskRepository {
        val items = mutableListOf<TaskEntity>()
        private var nextId = 1L

        override suspend fun saveTask(task: TaskEntity): Long {
            val saved = task.copy(id = nextId++)
            items += saved
            return saved.id
        }

        override suspend fun getAllTasks(): List<TaskEntity> = items.toList()

        override suspend fun getCommittedTasksForDate(dateIso: String): List<TaskEntity> {
            return items.filter { it.dateIso == dateIso && (it.status == "APPROVED" || it.status == "EXECUTED") }
        }

        override suspend fun updateTaskStatus(taskId: Long, status: String) {
            val idx = items.indexOfFirst { it.id == taskId }
            if (idx >= 0) items[idx] = items[idx].copy(status = status)
        }

        override fun observeAllTasks(): kotlinx.coroutines.flow.Flow<List<TaskEntity>> =
            kotlinx.coroutines.flow.flowOf(items.toList())

        override suspend fun deleteTask(taskId: Long) {
            items.removeIf { it.id == taskId }
        }

        override suspend fun updateTaskDetails(taskId: Long, title: String, dateIso: String?, startTime: String?) {
            val idx = items.indexOfFirst { it.id == taskId }
            if (idx >= 0) {
                items[idx] = items[idx].copy(title = title, dateIso = dateIso, startTime = startTime)
            }
        }

        override suspend fun deleteAllTasks() = items.clear()
    }

    private val fixedNow = ZonedDateTime.of(2026, 12, 7, 10, 0, 0, 0, ZoneId.of("Asia/Kolkata"))

    @Test
    fun detectsScheduleConflictAgainstPersistedApprovedTask() = runTest {
        val repo = FakeTaskRepository()
        repo.saveTask(
            TaskEntity(
                title = "Existing Meeting",
                dateIso = "2026-12-08",
                startTime = "14:00",
                durationMinutes = 60,
                actionType = TaskActionType.CALENDAR_EVENT.name,
                status = ProposalStatus.EXECUTED.name,
                createdAtEpochMs = 1L
            )
        )

        val orchestrator = ActionOrchestrator(repository = repo, clockNow = { fixedNow })
        val response = TaskResponse(
            intent = TaskIntent.CREATE_PLAN,
            tasks = listOf(
                ExtractedTask(
                    title = "Dentist",
                    rawDateText = "tomorrow",
                    startTime = "14:30",
                    durationMinutes = 30,
                    actionType = TaskActionType.CALENDAR_EVENT
                )
            )
        )

        val proposals = orchestrator.prepareProposals(response)
        assertEquals(1, proposals.size)
        assertTrue(proposals[0].canLaunchCalendar)
        assertTrue(proposals[0].conflicts.any { it.contains("Existing Meeting") })
    }

    @Test
    fun requiresExplicitDecisionAndPersistsApprovalOrRejection() = runTest {
        val repo = FakeTaskRepository()
        val orchestrator = ActionOrchestrator(repository = repo, clockNow = { fixedNow })
        val response = TaskResponse(
            intent = TaskIntent.SET_REMINDER,
            tasks = listOf(
                ExtractedTask(
                    title = "Submit Assignment",
                    rawDateText = "tomorrow",
                    startTime = null,
                    actionType = TaskActionType.ALARM
                )
            )
        )

        val proposals = orchestrator.prepareProposals(response)
        assertEquals(ProposalStatus.PENDING, proposals[0].status)
        assertFalse(proposals[0].canLaunchAlarm)

        val rejected = orchestrator.recordDecision(proposals[0], ProposalStatus.REJECTED)
        assertEquals(ProposalStatus.REJECTED, rejected.status)
        assertEquals(1, repo.getAllTasks().size)
        assertEquals("REJECTED", repo.getAllTasks()[0].status)
    }
}
