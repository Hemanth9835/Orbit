package com.praxis.orbit.memory

import com.praxis.orbit.data.SensitivityTier
import com.praxis.orbit.data.lifegraph.LifeGraphNodeType
import com.praxis.orbit.data.lifegraph.LifeGraphSensitivity
import java.util.Locale

data class MemoryWriteCandidate(
    val category: String,
    val subject: String,
    val content: String,
    val nodeType: String,
    val sensitivityTier: String,
    val lifeGraphSensitivity: String
)

/**
 * Think-Before-Remembering Write-Gate for ORBIT v2.
 * Prevents the self-poisoning memory loop where user questions ("What is my Wi-Fi password?"),
 * substring false positives ("shopping" matching "pin"), or scheduling commands ("my alarm didn't ring")
 * pollute memory_entries and defeat the Faithfulness Gate.
 */
object MemoryWriteGate {

    private val interrogativeStartRegex = Regex(
        """^(?:what|what's|whats|who|who's|when|where|why|how|did|do|does|can|could|would|should|is|are|was|were|will|tell\s+me|show\s+me|find|search|check|list|give\s+me|get\s+me)\b""",
        RegexOption.IGNORE_CASE
    )

    private val imperativeCommandRegex = Regex(
        """^(?:set\s+an?\s+|create\s+an?\s+|schedule\s+|book\s+|wake\s+me|remind\s+me|open\s+|launch\s+|call\s+|dial\s+|navigate\s+|take\s+me|directions\s+|play\s+|email\s+|send\s+email|draft\s+email|make\s+it|change\s+it|move\s+it)\b""",
        RegexOption.IGNORE_CASE
    )

    private val secretWordRegex = Regex(
        """\b(?:password|passcode|pin|otp|cvv|passport|pan\s*(?:number|card)?|aadhaar|aadhar|secret|netbanking|upi\s+pin|recovery\s+key|locker\s+code)\b""",
        RegexOption.IGNORE_CASE
    )

    private val financialWordRegex = Regex(
        """(?:₹|rs\.?|inr|\$)\s*\d|\b(?:spent|paid|expense|bill|invoice|receipt|rent|salary|emi)\b""",
        RegexOption.IGNORE_CASE
    )

    private val declarativeCueRegex = Regex(
        """\b(?:is|are|was|equals?|=|:|lives?\s+in|works?\s+at|prefers?|likes?|hates?|allergic\s+to|number\s+is|code\s+is|address\s+is)\b""",
        RegexOption.IGNORE_CASE
    )

    private val explicitRememberPrefixRegex = Regex(
        """^(?:remember\s+that\s+|remember\s+my\s+|remember\s+|note\s+that\s+|save\s+that\s+|save\s+my\s+)""",
        RegexOption.IGNORE_CASE
    )

    private val complaintNoiseRegex = Regex(
        """\b(?:didn't|did\s+not|doesn't|failed|broken|crash|error|not\s+working|my\s+bad|my\s+alarm)\b""",
        RegexOption.IGNORE_CASE
    )

    fun evaluate(userInput: String): MemoryWriteCandidate? {
        val cleaned = userInput.trim()
        if (cleaned.length < 6) return null
        val lower = cleaned.lowercase(Locale.ROOT)

        // 1. NEVER save questions (kills self-poisoning Faithfulness Gate bug)
        if (cleaned.endsWith("?") || interrogativeStartRegex.containsMatchIn(lower)) {
            return null
        }

        // 2. NEVER save device/scheduling commands or ephemeral complaints
        if (imperativeCommandRegex.containsMatchIn(lower) || complaintNoiseRegex.containsMatchIn(lower)) {
            return null
        }

        val hasExplicitRemember = explicitRememberPrefixRegex.containsMatchIn(lower)
        val hasDeclarative = declarativeCueRegex.containsMatchIn(lower)

        // 3. Credentials / Secrets (strict word boundary — "shopping" will NEVER match "pin")
        if (secretWordRegex.containsMatchIn(lower) && (hasExplicitRemember || hasDeclarative || lower.startsWith("my "))) {
            val subject = extractSubject(cleaned, defaultSubject = "Private Credential")
            return MemoryWriteCandidate(
                category = "secret",
                subject = subject,
                content = cleaned,
                nodeType = LifeGraphNodeType.SECRET,
                sensitivityTier = SensitivityTier.SECRET,
                lifeGraphSensitivity = LifeGraphSensitivity.SECRET
            )
        }

        // 4. Financial facts (explicit money/bill declaration, NOT "billion")
        if (financialWordRegex.containsMatchIn(lower) &&
            (Regex("""\d""").containsMatchIn(lower) || hasExplicitRemember)
        ) {
            val subject = extractSubject(cleaned, defaultSubject = "Expense / Bill")
            return MemoryWriteCandidate(
                category = "financial",
                subject = subject,
                content = cleaned,
                nodeType = if (Regex("""\b(bill|due|emi|rent)\b""", RegexOption.IGNORE_CASE).containsMatchIn(lower)) {
                    LifeGraphNodeType.BILL
                } else {
                    LifeGraphNodeType.EXPENSE
                },
                sensitivityTier = SensitivityTier.FINANCIAL,
                lifeGraphSensitivity = LifeGraphSensitivity.FINANCIAL
            )
        }

        // 5. Explicit personal facts & preferences
        if (hasExplicitRemember || (lower.startsWith("my ") && hasDeclarative)) {
            val isPreference = Regex("""\b(?:prefer|prefers|like|likes|love|favorite|favourite|allergic|hate)\b""", RegexOption.IGNORE_CASE)
                .containsMatchIn(lower)
            val subject = extractSubject(cleaned, defaultSubject = if (isPreference) "Preference" else "Personal Fact")
            return MemoryWriteCandidate(
                category = if (isPreference) "preference" else "fact",
                subject = subject,
                content = cleaned,
                nodeType = if (isPreference) LifeGraphNodeType.PREFERENCE else LifeGraphNodeType.NOTE,
                sensitivityTier = SensitivityTier.NORMAL,
                lifeGraphSensitivity = LifeGraphSensitivity.PRIVATE
            )
        }

        return null
    }

    private fun extractSubject(cleaned: String, defaultSubject: String): String {
        val stripped = cleaned
            .replace(explicitRememberPrefixRegex, "")
            .replace(Regex("""^my\s+""", RegexOption.IGNORE_CASE), "")
            .trim()
        val beforeCue = stripped.split(Regex("""\s+(?:is|are|was)\s+|:\s*|=""", RegexOption.IGNORE_CASE))
            .firstOrNull()
            ?.trim()
            ?.take(42)
        return if (!beforeCue.isNullOrBlank() && beforeCue.length in 2..42) {
            beforeCue.replaceFirstChar { it.titlecase(Locale.ROOT) }
        } else {
            defaultSubject
        }
    }
}
