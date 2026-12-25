package com.praxis.orbit.orchestrator

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.ZoneId
import java.time.ZonedDateTime

class Phase1FixesTest {

    @Test
    fun `detects synced external calendar conflicts during proposal preparation`() = runTest {
        val fixedNow = ZonedDateTime.of(2026, 12, 10, 10, 0, 0, 0, ZoneId.of("Asia/Kolkata"))
        val orchestrator = ActionOrchestrator(
            repository = null,
            externalConflictChecker = { _, startTime, _ ->
                if (startTime.hour == 15) listOf("Clashes with synced calendar: \"Office Sprint Sync\"") else emptyList()
            },
            clockNow = { fixedNow }
        )
        // Even with null repository, external calendar conflict checker still runs if wired properly;
        // verify internal + external path using a lightweight fake repository:
        val fakeRepo = object : com.praxis.orbit.data.TaskRepository {
            override suspend fun saveTask(task: com.praxis.orbit.data.TaskEntity) = 1L
            override suspend fun getAllTasks() = emptyList<com.praxis.orbit.data.TaskEntity>()
            override fun observeAllTasks() = kotlinx.coroutines.flow.flowOf(emptyList<com.praxis.orbit.data.TaskEntity>())
            override suspend fun getCommittedTasksForDate(dateIso: String) = emptyList<com.praxis.orbit.data.TaskEntity>()
            override suspend fun updateTaskStatus(taskId: Long, status: String) {}
            override suspend fun deleteTask(taskId: Long) {}
            override suspend fun updateTaskDetails(taskId: Long, title: String, dateIso: String?, startTime: String?) {}
            override suspend fun deleteAllTasks() {}
        }
        val orchWithRepo = ActionOrchestrator(
            repository = fakeRepo,
            externalConflictChecker = { _, startTime, _ ->
                if (startTime.hour == 15) listOf("Clashes with synced calendar: \"Office Sprint Sync\"") else emptyList()
            },
            clockNow = { fixedNow }
        )
        val response = TaskResponse(
            intent = TaskIntent.CREATE_PLAN,
            tasks = listOf(
                ExtractedTask(
                    title = "Meet Rahul",
                    rawDateText = "tomorrow",
                    startTime = "15:00",
                    durationMinutes = 30,
                    actionType = TaskActionType.CALENDAR_EVENT
                )
            )
        )
        val proposals = orchWithRepo.prepareProposals(response)
        assertTrue(proposals[0].conflicts.any { it.contains("Office Sprint Sync") })
    }
}
