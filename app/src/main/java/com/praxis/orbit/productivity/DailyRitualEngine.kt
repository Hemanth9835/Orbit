package com.praxis.orbit.productivity

import com.praxis.orbit.data.FinanceTransactionEntity
import com.praxis.orbit.data.LegalObligationEntity
import com.praxis.orbit.data.TaskEntity

enum class RitualPhase {
    MORNING_LOCK_IN,
    NIGHTLY_CLOSURE
}

data class DailyRitualCard(
    val phase: RitualPhase,
    val title: String,
    val priorities: List<String>,
    val ctaLabel: String
)

/**
 * Time-aware Morning Lock-In & Nightly Closure Ritual Engine.
 * Anchors the user's day at wake-up (top 3 priorities) and 10 PM (spend + bills + alarm).
 */
object DailyRitualEngine {

    fun buildForHour(
        hourOfDay: Int,
        transactions: List<FinanceTransactionEntity>,
        legalObligations: List<LegalObligationEntity>,
        tasks: List<TaskEntity>
    ): DailyRitualCard {
        val unpaid = transactions.filter { it.status != "PAID" }
        val totalSpent = transactions
            .filter { it.direction == "EXPENSE" || (it.direction == "PAYABLE" && it.status == "PAID") }
            .sumOf { it.amountMinorUnits } / 100.0
        val pendingTasks = tasks.filter {
            it.status.equals("PENDING", ignoreCase = true) ||
                it.status.equals("PROPOSED", ignoreCase = true) ||
                it.status.equals("APPROVED", ignoreCase = true)
        }
        val activeLegal = legalObligations.filter { it.status.equals("ACTIVE", ignoreCase = true) }

        return if (hourOfDay < 15) {
            val top3 = buildList {
                unpaid.firstOrNull()?.let { add("1. Pay ${it.merchantOrParty} (₹%.0f)".format(it.amountMinorUnits / 100.0)) }
                activeLegal.firstOrNull()?.let { add("${size + 1}. Review ${it.title}") }
                pendingTasks.firstOrNull()?.let { add("${size + 1}. Complete ${it.title}") }
                if (isEmpty()) add("1. Clear slate — focus on your top goal today")
            }.take(3)

            DailyRitualCard(
                phase = RitualPhase.MORNING_LOCK_IN,
                title = "☀️ Morning Lock-In",
                priorities = top3,
                ctaLabel = "Lock In Today ✓"
            )
        } else {
            DailyRitualCard(
                phase = RitualPhase.NIGHTLY_CLOSURE,
                title = "🌙 Nightly Closure",
                priorities = listOf(
                    "• Tracked spend: ₹%.0f".format(totalSpent),
                    "• ${unpaid.size} pending bill(s) • ${pendingTasks.size} open task(s)",
                    "• Ready to arm tomorrow's 06:30 AM alarm"
                ),
                ctaLabel = "Arm 6:30 AM & Close Day ✓"
            )
        }
    }
}
