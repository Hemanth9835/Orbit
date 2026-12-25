package com.praxis.orbit.personalization

import com.praxis.orbit.data.TaskEntity
import java.time.LocalDate

data class EmpathySuggestion(
    val title: String,
    val message: String,
    val suggestedMinutes: Int
)

/**
 * Guilt-free Adaptive Empathy Engine:
 * Detects consecutive missed/overdue study or task items and proposes
 * smaller, achievable wins (e.g. 60 min -> 20 min) instead of nagging.
 */
object AdaptiveEmpathyEngine {

    fun evaluateWorkload(
        tasks: List<TaskEntity>,
        currentDailyMinutes: Int = 60,
        todayIso: String = LocalDate.now().toString()
    ): EmpathySuggestion? {
        if (currentDailyMinutes <= 25) return null
        val overdueOrPending = tasks.filter { task ->
            val notDone = task.status.equals("PENDING", ignoreCase = true) ||
                task.status.equals("PROPOSED", ignoreCase = true) ||
                task.status.equals("APPROVED", ignoreCase = true)
            val isPastOrToday = task.dateIso == null || task.dateIso <= todayIso
            notDone && isPastOrToday
        }
        if (overdueOrPending.size < 2) return null

        val shrunk = (currentDailyMinutes / 3).coerceIn(15, 25)
        return EmpathySuggestion(
            title = "💛 Gentle Check-In",
            message = "You have ${overdueOrPending.size} pending items piling up. Want to shrink today's study block from $currentDailyMinutes min to a quick $shrunk-min win?",
            suggestedMinutes = shrunk
        )
    }
}
