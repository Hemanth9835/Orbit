package com.praxis.orbit.intelligence

import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.memory.PersonalMemoryLedger
import java.util.Locale

data class PendingActionProposal(
    val kind: String, // "Reminder" | "Alarm" | "Calendar" | "Dial"
    val title: String,
    val hour24: Int,
    val minute: Int,
    val timeLabel: String,
    val contactName: String? = null,
    val contactNumber: String? = null,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * Confirm-Once Action Gate (Phase 2):
 * Executes pending actions deterministically in < 100ms when the user replies
 * affirmatively ("yes", "you have to", "do it") instead of re-prompting the 4B LLM.
 */
object ConfirmOnceActionGate {

    private const val TTL_MS = 2 * 60_000L

    private val AFFIRMATIVE_SET = setOf(
        "yes", "yeah", "yep", "yup", "sure", "please", "do it", "you have to",
        "go ahead", "okay", "ok", "set it", "lock it in", "haan", "kar do", "yes please"
    )

    private val NEGATIVE_SET = setOf(
        "no", "nope", "nah", "cancel", "skip", "never mind", "nevermind", "don't", "dont", "mat karo"
    )

    private val MODIFIER_OR_EDIT_GUARD = Regex(
        """\d|\b(?:but|instead|change|shift|move|actually|except|not|tomorrow|today|morning|evening|tonight|night|remind(?:er)?|alarm|whatsapp|sms|message)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isAffirmative(utterance: String): Boolean {
        val clean = utterance.trim().lowercase(Locale.ROOT).trimEnd('.', '!', '?')
        if (clean.isBlank()) return false
        // Modifier Guard: if the user adds times, negations, edits, or >9 words after confirmation,
        // never blindly lock in an outdated proposal — let Gemma 4 handle the modification.
        if (MODIFIER_OR_EDIT_GUARD.containsMatchIn(clean)) return false
        if (clean.split(Regex("""\s+""")).size > 9) return false

        return clean in AFFIRMATIVE_SET ||
            clean.startsWith("yes,") ||
            clean.startsWith("yes ") ||
            clean.startsWith("yeah,") ||
            clean.startsWith("yeah ") ||
            clean.startsWith("sure ") ||
            clean.startsWith("ok ") ||
            clean.startsWith("okay ") ||
            clean.startsWith("proactively call me") ||
            clean.startsWith("you have to")
    }

    fun isNegative(utterance: String): Boolean {
        val clean = utterance.trim().lowercase(Locale.ROOT).trimEnd('.', '!', '?')
        return clean in NEGATIVE_SET ||
            clean.startsWith("no,") ||
            clean.startsWith("no ") ||
            clean.startsWith("cancel") ||
            clean.startsWith("skip") ||
            clean.startsWith("don't") ||
            clean.startsWith("dont")
    }

    fun isExpired(proposal: PendingActionProposal, nowMs: Long = System.currentTimeMillis()): Boolean =
        (nowMs - proposal.createdAtMs) > TTL_MS

    fun captureOpenProposalFromReply(
        reply: String,
        matchedContacts: List<ContactMatch>,
        ledger: PersonalMemoryLedger
    ): PendingActionProposal? {
        val trimmed = reply.trim()
        if (!trimmed.contains("?")) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        val asksConfirmation = lower.contains("should i") ||
            lower.contains("would you like me to") ||
            lower.contains("want me to") ||
            lower.contains("lock it in")
        if (!asksConfirmation) return null

        val extracted = ledger.extractTimedCommitments(trimmed).firstOrNull()
        val contact = matchedContacts.firstOrNull { c ->
            lower.contains(c.displayName.lowercase(Locale.ROOT))
        } ?: matchedContacts.firstOrNull()

        return when {
            lower.contains("dial") || (lower.contains("call") && lower.contains("now")) -> {
                if (contact != null) {
                    PendingActionProposal(
                        kind = "Dial",
                        title = "Call ${contact.displayName}",
                        hour24 = 0,
                        minute = 0,
                        timeLabel = "now",
                        contactName = contact.displayName,
                        contactNumber = contact.phoneNumber
                    )
                } else null
            }
            extracted != null -> {
                PendingActionProposal(
                    kind = if (lower.contains("alarm")) "Alarm" else if (lower.contains("calendar")) "Calendar" else "Reminder",
                    title = contact?.let { "Call ${it.displayName}" } ?: extracted.detail,
                    hour24 = extracted.hour24,
                    minute = extracted.minute,
                    timeLabel = extracted.timeLabel,
                    contactName = contact?.displayName,
                    contactNumber = contact?.phoneNumber
                )
            }
            else -> null
        }
    }
}
