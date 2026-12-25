package com.praxis.orbit.productivity

import com.praxis.orbit.data.FinanceTransactionEntity

enum class LifeModeType {
    OFFICE,
    STUDY,
    NIGHT
}

data class LifeModeBrief(
    val mode: LifeModeType,
    val title: String,
    val summaryLines: List<String>,
    val primaryActionLabel: String
)

/**
 * Deterministic 1-tap Life Mode orchestrator (<10 ms, 0 LLM cost).
 * Bundles multi-step daily checklists into single-tap Office, Study, and Night routines.
 */
object LifeModeRoutineEngine {

    fun buildBrief(
        mode: LifeModeType,
        transactions: List<FinanceTransactionEntity>,
        legalCount: Int = 0,
        preferredStudyHour: Int = 19
    ): LifeModeBrief {
        val unpaid = transactions.filter { it.status != "PAID" }
        val totalSpent = transactions.filter { it.direction == "EXPENSE" }.sumOf { it.amountMinorUnits } / 100.0

        return when (mode) {
            LifeModeType.OFFICE -> LifeModeBrief(
                mode = LifeModeType.OFFICE,
                title = "🏢 Leaving for Office",
                summaryLines = listOf(
                    "• ${unpaid.size} pending bill(s) tracked • $legalCount active legal item(s)",
                    "• Ready to launch navigation & keep your morning on track"
                ),
                primaryActionLabel = "Launch Maps ↗"
            )

            LifeModeType.STUDY -> LifeModeBrief(
                mode = LifeModeType.STUDY,
                title = "📚 Study Focus Mode",
                summaryLines = listOf(
                    "• Preferred study window: %02d:00".format(preferredStudyHour.coerceIn(0, 23)),
                    "• Starts a 45-minute distraction-free offline focus block"
                ),
                primaryActionLabel = "Start 45m Focus"
            )

            LifeModeType.NIGHT -> LifeModeBrief(
                mode = LifeModeType.NIGHT,
                title = "🌙 Night Wrap-Up",
                summaryLines = listOf(
                    "• Tracked spend: ₹%.0f • ${unpaid.size} pending bill(s) left".format(totalSpent),
                    "• Lock in tomorrow morning's 06:30 AM wake-up alarm"
                ),
                primaryActionLabel = "Arm 6:30 AM Alarm"
            )
        }
    }
}
