package com.praxis.orbit.productivity

import com.praxis.orbit.data.FinanceTransactionEntity
import com.praxis.orbit.data.LegalObligationEntity
import com.praxis.orbit.data.PersonEntity
import java.time.LocalDate
import java.time.format.DateTimeFormatter

enum class NudgeType {
    BILL_DUE,
    BIRTHDAY_SOON,
    LEGAL_DEADLINE,
    NEGLECTED_FRIEND
}

data class ProactiveNudge(
    val id: String,
    val type: NudgeType,
    val title: String,
    val subtitle: String,
    val actionLabel: String,
    val targetId: Long = 0L,
    val queryPrompt: String
)

/**
 * Ranks high-urgency personal items (unpaid bills, upcoming birthdays, legal deadlines,
 * neglected inner-circle friends) into 1-tap proactive nudges.
 */
object ProactiveNudgeEngine {

    private val mmDdFormatter = DateTimeFormatter.ofPattern("MM-dd")

    fun buildFromSnapshot(
        transactions: List<FinanceTransactionEntity>,
        people: List<PersonEntity>,
        legalObligations: List<LegalObligationEntity>,
        today: LocalDate = LocalDate.now(),
        nowMs: Long = System.currentTimeMillis()
    ): List<ProactiveNudge> {
        val nudges = mutableListOf<ProactiveNudge>()

        // 1. Unpaid / Pending Bills (highest urgency -> 1-tap Mark Paid)
        transactions.filter { it.status != "PAID" }.take(3).forEach { tx ->
            val amt = "₹%.0f".format(tx.amountMinorUnits / 100.0)
            nudges += ProactiveNudge(
                id = "bill_${tx.id}",
                type = NudgeType.BILL_DUE,
                title = "💸 ${tx.merchantOrParty} • $amt",
                subtitle = tx.dueDateIso?.let { "Due $it • Tap to mark paid" } ?: "Pending bill • Tap to mark paid",
                actionLabel = "Mark Paid ✓",
                targetId = tx.id,
                queryPrompt = "Show my pending bills and expenses"
            )
        }

        // 2. Upcoming Birthdays (next 7 days)
        val windowMmDd = (0L..7L).map { today.plusDays(it).format(mmDdFormatter) }.toSet()
        people.filter { it.birthdayMmDd in windowMmDd }.take(2).forEach { person ->
            nudges += ProactiveNudge(
                id = "bday_${person.id}",
                type = NudgeType.BIRTHDAY_SOON,
                title = "🎂 ${person.fullName} (${person.birthdayMmDd})",
                subtitle = person.notes.ifBlank { "Upcoming birthday — tap for gift ideas" }.take(45),
                actionLabel = "Recall",
                targetId = person.id,
                queryPrompt = "What do I remember about ${person.fullName}?"
            )
        }

        // 3. Active Legal / Lease Deadlines
        legalObligations.filter { it.status == "ACTIVE" }.take(2).forEach { legal ->
            nudges += ProactiveNudge(
                id = "legal_${legal.id}",
                type = NudgeType.LEGAL_DEADLINE,
                title = "⚖️ ${legal.title}",
                subtitle = legal.expiryOrDueDateIso?.let { "Due $it" } ?: "Active legal item",
                actionLabel = "Review",
                targetId = legal.id,
                queryPrompt = "Check deadline for ${legal.title}"
            )
        }

        // 4. Neglected Friends (>90 days)
        val cutoff90d = nowMs - 90L * 86_400_000L
        people.filter { it.lastContactedEpochMs != null && it.lastContactedEpochMs < cutoff90d }
            .take(1)
            .forEach { person ->
                nudges += ProactiveNudge(
                    id = "catchup_${person.id}",
                    type = NudgeType.NEGLECTED_FRIEND,
                    title = "👋 Catch up with ${person.fullName}",
                    subtitle = "Haven't connected in 90+ days",
                    actionLabel = "Say Hi",
                    targetId = person.id,
                    queryPrompt = "What do I remember about ${person.fullName}?"
                )
            }

        return nudges
    }
}
