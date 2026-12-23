package com.praxis.orbit.execution

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.provider.AlarmClock
import com.praxis.orbit.orchestrator.ProposedTaskAction
import com.praxis.orbit.productivity.TaskReminderScheduler
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime

/**
 * Reliable alarm executor for ORBIT v2:
 * - Same-day / next-24h alarms: launches Android's system Clock app safely with permission/activity guards.
 * - Future-date alarms (e.g., "6:00 PM on 7th December" > 1 day away): routes to Doze-aware
 *   AlarmManager/Reminder scheduling instead of silently dropping the date.
 */
object AlarmAdapter {

    fun isFutureDatedAlarm(
        proposal: ProposedTaskAction,
        today: LocalDate = LocalDate.now()
    ): Boolean {
        val targetDate = proposal.resolvedDate ?: return false
        return targetDate.isAfter(today.plusDays(1))
    }

    fun launchSetAlarm(
        context: Context,
        proposal: ProposedTaskAction,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())
    ): ActionExecutionResult {
        val startTime = proposal.resolvedStartTime
            ?: return ActionExecutionResult.Unavailable("Cannot set alarm: start time is missing.")

        // Android AlarmClock.ACTION_SET_ALARM does not support arbitrary future calendar dates.
        // Route future-dated alarms to exact local reminder scheduling so the date is never silently lost.
        if (isFutureDatedAlarm(proposal, now.toLocalDate())) {
            val targetDate = proposal.resolvedDate!!
            TaskReminderScheduler.scheduleFor(
                context = context,
                title = proposal.task.title,
                body = "Scheduled alarm for $targetDate at $startTime",
                targetDate = targetDate,
                targetTime = startTime,
                now = now
            )
            return ActionExecutionResult.Launched(
                "Scheduled future alarm reminder for \"${proposal.task.title}\" on $targetDate at $startTime."
            )
        }

        val intent = Intent(AlarmClock.ACTION_SET_ALARM).apply {
            putExtra(AlarmClock.EXTRA_HOUR, startTime.hour)
            putExtra(AlarmClock.EXTRA_MINUTES, startTime.minute)
            putExtra(AlarmClock.EXTRA_MESSAGE, proposal.task.title)
            putExtra(AlarmClock.EXTRA_SKIP_UI, false)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(intent)
            ActionExecutionResult.Launched("Opened Clock to set \"${proposal.task.title}\" at $startTime.")
        } catch (_: ActivityNotFoundException) {
            ActionExecutionResult.Unavailable("No Clock app found to handle alarm intents.")
        } catch (se: SecurityException) {
            ActionExecutionResult.Unavailable("Alarm permission denied by system: ${se.message}")
        }
    }
}
