package com.praxis.orbit.security

data class SanitizedByokPayload(
    val standaloneQuery: String,
    val redactedCount: Int
)

data class ReversibleScrubResult(
    val scrubbedText: String,
    val tokenToOriginal: Map<String, String>,
    val redactedCount: Int,
    val categoriesFound: List<String>
) {
    fun restoreOriginals(textWithTokens: String = scrubbedText): String {
        var restored = textWithTokens
        tokenToOriginal.forEach { (token, original) ->
            restored = restored.replace(token, original)
        }
        return restored
    }
}

/**
 * Zero-Leak Privacy Sanitizer & Reversible PII Shield:
 * 1) `sanitizeForDeepReasoning`: strips emails, phones, numeric IDs cleanly before any external call.
 * 2) `scrubForExternalShare`: India-ready reversible masking (PAN, Aadhaar, UPI ID, IFSC, Email,
 *    Phone, Bank Account, and ₹/Rs. amounts) so users can safely paste sensitive drafts into cloud apps
 *    and restore original values locally afterward.
 */
object SilentByokSanitizer {

    private val EMAIL_REGEX = Regex("""[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}""")
    private val PAN_REGEX = Regex("""\b[A-Z]{5}\d{4}[A-Z]\b""")
    private val AADHAAR_REGEX = Regex("""\b\d{4}[\s-]?\d{4}[\s-]?\d{4}\b""")
    private val IFSC_REGEX = Regex("""\b[A-Z]{4}0[A-Z0-9]{6}\b""")
    private val UPI_REGEX = Regex("""\b[A-Za-z0-9.\-_]{2,}@(?:okaxis|okhdfcbank|okicici|oksbi|ybl|ibl|axl|paytm|upi|apl|fbl|icici|sbi|hdfcbank|kotak)\b""", RegexOption.IGNORE_CASE)
    private val PHONE_REGEX = Regex("""(?:\+?\d{1,3}[\s-]?)?(?:\(?\d{3,5}\)?[\s-]?)\d{3,5}(?:[\s-]?\d{3,5})?""")
    private val ACCOUNT_REGEX = Regex("""\b\d{9,18}\b""")
    private val AMOUNT_REGEX = Regex("""(?:₹|Rs\.?|INR)\s*[\d,]+(?:\.\d{1,2})?""", RegexOption.IGNORE_CASE)

    fun sanitizeForDeepReasoning(rawQuery: String): SanitizedByokPayload {
        var text = rawQuery.trim()
        var count = 0

        listOf(EMAIL_REGEX, PAN_REGEX, AADHAAR_REGEX, IFSC_REGEX, UPI_REGEX, PHONE_REGEX, ACCOUNT_REGEX).forEach { regex ->
            val matches = regex.findAll(text).count()
            if (matches > 0) {
                count += matches
                text = regex.replace(text, "[REDACTED]")
            }
        }

        return SanitizedByokPayload(
            standaloneQuery = text,
            redactedCount = count
        )
    }

    fun scrubForExternalShare(rawText: String, knownNames: List<String> = emptyList()): ReversibleScrubResult {
        var working = rawText.trim()
        if (working.isBlank()) {
            return ReversibleScrubResult("", emptyMap(), 0, emptyList())
        }
        val tokenMap = linkedMapOf<String, String>()
        val categories = linkedSetOf<String>()

        fun maskPattern(regex: Regex, prefix: String, categoryLabel: String) {
            var idx = 0
            working = regex.replace(working) { match ->
                val raw = match.value
                // Avoid re-masking existing placeholders
                if (raw.startsWith("[") && raw.endsWith("]")) return@replace raw
                idx++
                val token = "[${prefix}_$idx]"
                tokenMap[token] = raw
                categories += categoryLabel
                token
            }
        }

        // Order matters: more specific Indian identifiers before generic digit sequences
        maskPattern(EMAIL_REGEX, "EMAIL", "Email")
        maskPattern(UPI_REGEX, "UPI", "UPI ID")
        maskPattern(PAN_REGEX, "PAN", "PAN")
        maskPattern(IFSC_REGEX, "IFSC", "IFSC")
        maskPattern(AADHAAR_REGEX, "AADHAAR", "Aadhaar")
        maskPattern(ACCOUNT_REGEX, "ACCOUNT", "Account No.")
        maskPattern(AMOUNT_REGEX, "AMOUNT", "Amount")
        maskPattern(PHONE_REGEX, "PHONE", "Phone")

        var personIdx = 0
        knownNames
            .map { it.trim() }
            .filter { it.length >= 3 }
            .distinctBy { it.lowercase() }
            .sortedByDescending { it.length }
            .forEach { name ->
                val nameRegex = Regex("""\b${Regex.escape(name)}\b""", RegexOption.IGNORE_CASE)
                if (nameRegex.containsMatchIn(working)) {
                    personIdx++
                    val token = "[PERSON_$personIdx]"
                    val firstHit = nameRegex.find(working)?.value ?: name
                    tokenMap[token] = firstHit
                    categories += "Name"
                    working = nameRegex.replace(working, token)
                }
            }

        return ReversibleScrubResult(
            scrubbedText = working,
            tokenToOriginal = tokenMap,
            redactedCount = tokenMap.size,
            categoriesFound = categories.toList()
        )
    }
}
