package com.praxis.orbit.companion

import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.memory.LedgerCommitment
import com.praxis.orbit.retrieval.ScheduleTemporalEngine
import com.praxis.orbit.vault.VaultSearchHit
import java.time.LocalTime
import java.util.Locale
import kotlin.math.abs

data class CuriosityPreflightResult(
    val attachedVaultTitle: String? = null,
    val hasScheduleConflict: Boolean = false,
    val conflictDetail: String? = null,
    val curiousFollowUp: String? = null
)

/**
 * Curiosity Pre-Flight Engine (< 30 ms, 100% on-device):
 * Whenever the user schedules a reminder or event, Orbit pauses to check:
 * 1) Encrypted Vault match (or missing doc hint if user mentions RC/insurance/NDA/bill/passport/report)
 * 2) Schedule overlap within +/- 25 min on the same day
 * 3) Contact + sensitive-doc privacy readiness
 * Returns AT MOST ONE crisp, genuinely helpful follow-up question so Orbit feels attentive, not noisy.
 */
object CuriosityPreflightEngine {

    private val DOC_KEYWORDS = listOf(
        "insurance", "policy", "rc ", "rc paper", "passport", "aadhaar", "pan ",
        "nda", "lease", "contract", "agreement", "invoice", "bill", "receipt",
        "blood report", "lab report", "prescription", "ticket", "document", "pdf"
    )
    private val SENSITIVE_DOC_KEYWORDS = listOf(
        "insurance", "rc ", "rc paper", "passport", "aadhaar", "pan ", "bank", "statement", "tax", "nda", "medical"
    )

    fun evaluate(
        title: String,
        hour24: Int,
        minute: Int,
        dateLabel: String,
        matchedContact: ContactMatch?,
        vaultHits: List<VaultSearchHit>,
        existingCommitments: List<LedgerCommitment>
    ): CuriosityPreflightResult {
        val lowerTitle = "${title.lowercase(Locale.ROOT)} "
        val targetMins = hour24 * 60 + minute
        val mentionsDoc = DOC_KEYWORDS.any { lowerTitle.contains(it) }
        val isSensitiveDoc = SENSITIVE_DOC_KEYWORDS.any { lowerTitle.contains(it) }
        val topVault = if (mentionsDoc) vaultHits.firstOrNull() else null
        val hasContact = matchedContact != null

        // 1. Check same-day schedule proximity (+/- 25 min)
        val conflict = existingCommitments.firstOrNull { c ->
            if (c.completed || c.kind.equals("Note", ignoreCase = true)) return@firstOrNull false
            val sameDay = c.dateLabel.equals(dateLabel, ignoreCase = true) ||
                (dateLabel.equals("Today", ignoreCase = true) && c.dateLabel.isBlank())
            if (!sameDay) return@firstOrNull false
            if (c.detail.equals(title.trim(), ignoreCase = true)) return@firstOrNull false
            val parsed = ScheduleTemporalEngine.parseTimeLabel(c.timeLabel) ?: return@firstOrNull false
            val cMins = parsed.hour * 60 + parsed.minute
            abs(cMins - targetMins) <= 25
        }
        val contactFirst = matchedContact?.displayName
            ?.split(Regex("""\s+"""))
            ?.firstOrNull()
            ?.takeIf { it.isNotBlank() }

        val followUp = when {
            conflict != null -> {
                "Heads up — that sits right next to \"${conflict.detail}\" (${conflict.timeLabel}). Want me to nudge it 30 minutes?"
            }
            topVault != null && hasContact && isSensitiveDoc -> {
                "I found \"${topVault.title}\" in your vault — want me to keep it and ${contactFirst}'s contact (with PII mask option) ready when I call?"
            }
            topVault != null -> {
                "I found \"${topVault.title}\" in your private vault — want me to keep it attached when I call you?"
            }
            mentionsDoc && hasContact -> {
                "I don't see that file in your private vault yet — tap + to save it locally so I can have it ready for $contactFirst."
            }
            mentionsDoc -> {
                "I don't see that document in your vault yet — want to drop the PDF or photo via + so it's ready on time?"
            }
            lowerTitle.contains("call ") && !hasContact -> {
                "Who should I link this call to so I can pull their number straight into your reminder?"
            }
            lowerTitle.contains("grocer") || lowerTitle.contains("buy ") -> {
                "Anything specific you want on your list so I can remind you right before you head out?"
            }
            else -> null
        }

        return CuriosityPreflightResult(
            attachedVaultTitle = topVault?.displayTitle ?: topVault?.title,
            hasScheduleConflict = conflict != null,
            conflictDetail = conflict?.let { "${it.timeLabel} ${it.detail}" },
            curiousFollowUp = followUp
        )
    }

    fun hasDocumentKeyword(title: String): Boolean {
        val lower = "${title.lowercase(Locale.ROOT)} "
        return DOC_KEYWORDS.any { lower.contains(it) }
    }

    fun formatLocalTimeLabel(hour24: Int, minute: Int): String =
        LocalTime.of(hour24.coerceIn(0, 23), minute.coerceIn(0, 59)).toString()
}
