package com.praxis.orbit.productivity

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskPriority
import java.time.LocalDate
import java.time.temporal.ChronoUnit

data class StudyPlanRequest(
    val subject: String,
    val examDate: LocalDate,
    val dailyMinutes: Int = 60,
    val startDate: LocalDate = LocalDate.now()
)

/**
 * Deterministic Productivity Agent for M11:
 * Generates structured study-block proposals without requiring cloud or large-LLM calls.
 */
class StudyPlannerAgent {

    fun generateStudyBlocks(
        request: StudyPlanRequest,
        maxBlocks: Int = 7
    ): List<ExtractedTask> {
        val cleanSubject = request.subject.trim().ifBlank { "Study Session" }
        val daysBetween = ChronoUnit.DAYS.between(request.startDate, request.examDate).toInt()
        if (daysBetween <= 0) return emptyList()

        val count = daysBetween.coerceAtMost(maxBlocks)
        val duration = request.dailyMinutes.coerceIn(15, 240)

        return (0 until count).map { offset ->
            val targetDate = request.startDate.plusDays(offset.toLong())
            ExtractedTask(
                title = "$cleanSubject Prep (Day ${offset + 1})",
                rawDateText = targetDate.toString(),
                startTime = "18:00",
                durationMinutes = duration,
                priority = if (daysBetween - offset <= 2) TaskPriority.HIGH else TaskPriority.MEDIUM,
                actionType = TaskActionType.CALENDAR_EVENT
            )
        }
    }
}
