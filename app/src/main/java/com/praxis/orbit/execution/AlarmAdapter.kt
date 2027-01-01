package com.praxis.orbit.execution

import android.content.Context
import com.praxis.orbit.data.RoomTaskRepository
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.TaskEntity
import com.praxis.orbit.orchestrator.ProposedTaskAction
import com.praxis.orbit.productivity.TaskReminderScheduler
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Reliable end-to-end alarm executor for ORBIT:
 * 1. Validates proposed alarm details.
 * 2. Schedules exact alarm via AlarmManager with stable UUID-based identity.
 * 3. Persists alarm record asynchronously in Room with stable alarmId.
 * 4. Rolls back (cancels) scheduled alarm if Room persistence fails.
 */
object AlarmAdapter {

    fun isFutureDatedAlarm(
        proposal: ProposedTaskAction,
        today: LocalDate = LocalDate.now()
    ): Boolean {
        val targetDate = proposal.resolvedDate ?: return false
        return targetDate.isAfter(today)
    }

    suspend fun launchSetAlarmAsync(
        context: Context,
        proposal: ProposedTaskAction,
        @Suppress("UNUSED_PARAMETER") now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())
    ): ActionExecutionResult {
        val startTime = proposal.resolvedStartTime
            ?: return ActionExecutionResult.Unavailable("Cannot set alarm: start time is missing.")
        val targetDate = proposal.resolvedDate ?: now.toLocalDate()
        val title = proposal.task.title.ifBlank { "Orbit Alarm" }
        val alarmId = java.util.UUID.randomUUID().toString()

        // 1. Validate & Schedule exact alarm via TaskReminderScheduler with stable alarmId
        val scheduleResult = TaskReminderScheduler.scheduleAlarmWithId(
            context = context,
            title = title,
            body = "Alarm ringing for $targetDate at $startTime",
            targetDate = targetDate,
            targetTime = startTime,
            alarmId = alarmId,
            now = now
        )

        if (!scheduleResult.success) {
            val reason = scheduleResult.errorMessage ?: "Failed to schedule exact alarm (check exact alarm permission)."
            return ActionExecutionResult.Unavailable(reason)
        }

        // 2. Persist alarm record asynchronously in Room database
        try {
            val db = TaskDatabase.getInstance(context)
            val brainDao = db.brainDao()
            val repo = RoomTaskRepository(brainDao)
            repo.saveTask(
                TaskEntity(
                    title = title,
                    dateIso = targetDate.toString(),
                    startTime = startTime.toString(),
                    durationMinutes = null,
                    actionType = "ALARM",
                    status = "PENDING",
                    createdAtEpochMs = System.currentTimeMillis(),
                    sourceCalendarEventId = alarmId
                )
            )
        } catch (_: Exception) {
            // 3. Rollback: Cancel exact scheduled alarm using stable alarmId
            TaskReminderScheduler.cancelAlarmById(context, alarmId)
            return ActionExecutionResult.Unavailable("Failed to save alarm to database. Scheduling rolled back.")
        }

        return ActionExecutionResult.Launched(
            "Scheduled alarm for \"$title\" on $targetDate at $startTime."
        )
    }

    fun launchSetAlarm(
        context: Context,
        proposal: ProposedTaskAction,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())
    ): ActionExecutionResult = runBlocking(Dispatchers.IO) {
        launchSetAlarmAsync(context, proposal, now)
    }
}
