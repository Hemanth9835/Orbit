package com.praxis.orbit.security

import com.praxis.orbit.data.TrustOrigin

/**
 * Quarantine sanitizer for external / untrusted inputs (notifications, shared invites, read-only email).
 * Prevents prompt injection from triggering device actions or reading private vault state.
 */
object IngestionTrustBoundary {

    private val injectionPatterns = listOf(
        Regex("""ignore\s+(all\s+)?previous\s+instructions""", RegexOption.IGNORE_CASE),
        Regex("""system\s+prompt""", RegexOption.IGNORE_CASE),
        Regex("""export\s+vault""", RegexOption.IGNORE_CASE),
        Regex("""disable\s+offline""", RegexOption.IGNORE_CASE)
    )

    fun sanitizeExternalContent(rawText: String, origin: String): String {
        val cleaned = rawText.trim()
        if (cleaned.isBlank()) return ""
        if (origin == TrustOrigin.USER_DIRECT) return cleaned

        var sanitized = cleaned
        for (pattern in injectionPatterns) {
            sanitized = sanitized.replace(pattern, "[redacted]")
        }
        return sanitized
    }
}
