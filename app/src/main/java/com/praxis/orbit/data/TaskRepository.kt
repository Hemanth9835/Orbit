package com.praxis.orbit.data

import com.praxis.orbit.data.brain.BrainCommitment
import com.praxis.orbit.data.brain.BrainCommitmentKind
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.repository.BrainRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

interface TaskRepository {
    suspend fun saveTask(task: TaskEntity): Long
    suspend fun getAllTasks(): List<TaskEntity>
    fun observeAllTasks(): Flow<List<TaskEntity>>
    suspend fun getCommittedTasksForDate(dateIso: String): List<TaskEntity>
    suspend fun updateTaskStatus(taskId: Long, status: String)
    suspend fun deleteTask(taskId: Long)
    suspend fun updateTaskDetails(taskId: Long, title: String, dateIso: String?, startTime: String?)
    suspend fun deleteAllTasks()
}

/**
 * Brain v9 TaskRepository backed directly by the unified `commitments` table in [BrainDao].
 * Automatically links newly saved tasks to matching Goal/Person entities in `brain_entities`!
 */
class RoomTaskRepository(private val brainDao: BrainDao) : TaskRepository {

    override suspend fun saveTask(task: TaskEntity): Long {
        val norm = BrainRepository.normalizeKey(task.title)
        // Preserve ordinary task/reminder deduplication while ensuring alarms are independently inserted as separate records
        if (task.actionType != "ALARM") {
            val existing = brainDao.findActiveCommitmentByTitle(norm)
            if (existing != null) {
                brainDao.updateCommitmentDetails(
                    id = existing.id,
                    title = task.title,
                    normTitle = norm,
                    dateIso = task.dateIso ?: existing.dueDateIso,
                    startTime = task.startTime ?: existing.startTime,
                    now = System.currentTimeMillis()
                )
                return existing.id
            }
        }
        val linkedEntityId = brainDao.findActiveEntityByTitle(norm)?.id
        val kind = when (task.actionType) {
            "ALARM" -> BrainCommitmentKind.ALARM
            "CALENDAR_EVENT" -> BrainCommitmentKind.CALENDAR
            else -> BrainCommitmentKind.REMINDER
        }
        return brainDao.insertCommitment(
            BrainCommitment(
                entityId = linkedEntityId,
                title = task.title,
                normalizedTitle = norm,
                kind = kind,
                dueDateIso = task.dateIso,
                startTime = task.startTime,
                durationMinutes = task.durationMinutes,
                status = task.status,
                calendarEventId = task.sourceCalendarEventId,
                conflictStatus = task.conflictStatus,
                createdAt = task.createdAtEpochMs,
                updatedAt = task.createdAtEpochMs
            )
        )
    }

    override suspend fun getAllTasks(): List<TaskEntity> =
        brainDao.getAllCommitments().map { it.toTaskEntity() }

    override fun observeAllTasks(): Flow<List<TaskEntity>> =
        brainDao.observeAllCommitments().map { list -> list.map { it.toTaskEntity() } }

    override suspend fun getCommittedTasksForDate(dateIso: String): List<TaskEntity> =
        brainDao.getCommitmentsForDate(dateIso).map { it.toTaskEntity() }

    override suspend fun updateTaskStatus(taskId: Long, status: String) =
        brainDao.updateCommitmentStatus(taskId, status)

    override suspend fun deleteTask(taskId: Long) =
        brainDao.deleteCommitmentById(taskId)

    override suspend fun updateTaskDetails(taskId: Long, title: String, dateIso: String?, startTime: String?) {
        val norm = BrainRepository.normalizeKey(title)
        brainDao.updateCommitmentDetails(taskId, title, norm, dateIso, startTime)
    }

    override suspend fun deleteAllTasks() = brainDao.deleteAllCommitments()

    private fun BrainCommitment.toTaskEntity(): TaskEntity = TaskEntity(
        id = id,
        title = title,
        dateIso = dueDateIso,
        startTime = startTime,
        durationMinutes = durationMinutes,
        actionType = when (kind) {
            BrainCommitmentKind.ALARM -> "ALARM"
            BrainCommitmentKind.CALENDAR -> "CALENDAR_EVENT"
            else -> "TASK_ONLY"
        },
        status = status,
        createdAtEpochMs = createdAt,
        sourceCalendarEventId = calendarEventId,
        conflictStatus = conflictStatus
    )
}
