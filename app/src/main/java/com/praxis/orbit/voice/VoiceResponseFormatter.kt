package com.praxis.orbit.voice

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskResponse

/**
 * Formats structured Orbit task proposals into concise, natural spoken confirmations.
 * Summarizes ALL tasks in multi-task responses and includes dates for alarms/tasks.
 */
object VoiceResponseFormatter {

    fun formatSpokenSummary(response: TaskResponse): String {
        if (response.tasks.isEmpty()) {
            return response.missingInformation.firstOrNull()
                ?: "I could not extract a task from that. Please try again."
        }
        if (response.tasks.size == 1) {
            return "Ready to ${describeTask(response.tasks.first())}. Please confirm."
        }
        val items = response.tasks.joinToString(", and ") { describeTask(it) }
        return "Ready for ${response.tasks.size} actions: $items. Please confirm."
    }

    private fun describeTask(task: ExtractedTask): String {
        val datePart = task.rawDateText?.let { " on $it" } ?: ""
        val timePart = task.startTime?.let { " for $it" } ?: ""
        return when (task.actionType) {
            TaskActionType.ALARM -> {
                val alarmDatePart = task.rawDateText
                    ?.takeIf { !it.equals("today", ignoreCase = true) }
                    ?.let { " on $it" }
                    ?: ""
                val titlePart = if (task.title.isNotBlank() && !task.title.equals("Alarm", ignoreCase = true)) " to ${task.title}" else ""
                "set alarm${timePart}${alarmDatePart}${titlePart}"
            }
            TaskActionType.CALENDAR_EVENT -> {
                val atTime = task.startTime?.let { " at $it" } ?: ""
                "schedule ${task.title}${datePart}${atTime}"
            }
            TaskActionType.TASK_ONLY -> "save task ${task.title}${datePart}"
        }
    }
}
