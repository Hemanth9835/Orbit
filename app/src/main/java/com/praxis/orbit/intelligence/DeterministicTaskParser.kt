package com.praxis.orbit.intelligence

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskResponse

/**
 * Deterministic Kotlin parser used both for <5ms fast-path commands and as fallback
 * when the on-device SLM emits malformed JSON. Never invents missing fields.
 */
object DeterministicTaskParser {

    fun extractDateText(input: String): String? =
        ChronosTemporalParser.extractDateText(input)

    fun parseOrNull(userInput: String): TaskResponse? {
        val cleaned = ChronosTemporalParser.normalizeInput(userInput)
        if (cleaned.isBlank()) return null
        val lower = cleaned.lowercase()

        val isAlarm = lower.contains("alarm") || lower.contains("wake me")
        val isReminder = !isAlarm && (
            lower.contains("remind me") || lower.contains("reminder") ||
                lower.contains("don't forget") || lower.contains("dont forget")
            )
        val isCalendar = !isAlarm && !isReminder && (
            lower.contains("schedule") || lower.contains("meeting") || lower.contains("meet ") ||
                lower.contains("appointment") || lower.contains("event") || lower.contains("calendar") ||
                lower.contains("book ") || lower.contains("dentist") || lower.contains("doctor") ||
                (lower.contains("call ") && (extract24HourTime(cleaned) != null || extractDateText(cleaned) != null))
            )
        val isTaskOnly = !isAlarm && !isReminder && !isCalendar && (
            lower.contains("note") || lower.contains("todo") || lower.contains("to-do") ||
                lower.contains("task") || lower.contains("remember to") || lower.contains("study")
            )

        if (!isAlarm && !isReminder && !isCalendar && !isTaskOnly) return null

        val temporal = ChronosTemporalParser.extractAll(cleaned)
        val startTime = temporal.startTime24h
        val rawDate = temporal.rawDateText
        val durationMinutes = temporal.durationMinutes

        val actionType = when {
            isAlarm -> TaskActionType.ALARM
            isCalendar -> TaskActionType.CALENDAR_EVENT
            else -> TaskActionType.TASK_ONLY
        }
        val intent = when {
            isAlarm || isReminder -> TaskIntent.SET_REMINDER
            else -> TaskIntent.CREATE_PLAN
        }
        val title = ChronosTemporalParser.extractCleanTitle(cleaned, actionType)

        val missing = buildList {
            if (isAlarm && startTime == null) add("Alarm time is missing.")
            if (isCalendar && rawDate == null) add("Event date is missing.")
        }

        return TaskResponse(
            intent = intent,
            tasks = listOf(
                ExtractedTask(
                    title = title,
                    rawDateText = rawDate,
                    startTime = startTime,
                    durationMinutes = durationMinutes,
                    priority = null,
                    actionType = actionType
                )
            ),
            missingInformation = missing,
            requiresClarification = missing.isNotEmpty(),
            requiresApproval = true,
            rawInput = userInput.trim()
        )
    }

    internal fun extract24HourTime(input: String): String? =
        ChronosTemporalParser.extract24HourTime(input)
}
