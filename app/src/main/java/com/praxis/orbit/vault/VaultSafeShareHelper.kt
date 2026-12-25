package com.praxis.orbit.vault

import com.praxis.orbit.security.SilentByokSanitizer

data class SafeShareDraft(
    val title: String,
    val safeText: String,
    val maskedCount: Int,
    val categoriesMasked: List<String>
)

/**
 * Privacy-Safe Document Sharing Helper (Stage 2):
 * Builds a clean, redacted text summary from a Vault document (masking PAN, Aadhaar,
 * phone numbers, emails, UPI IDs, IFSC codes, and amounts via [SilentByokSanitizer])
 * so users can share key details (e.g., policy validity or vehicle no.) without leaking PII.
 */
object VaultSafeShareHelper {

    fun buildSafeSummary(
        hit: VaultSearchHit,
        knownNames: List<String> = emptyList()
    ): SafeShareDraft {
        val hlLines = hit.highlights
            .filterNot { (k, _) -> k.equals("Password", ignoreCase = true) || k.equals("PAN", ignoreCase = true) }
            .joinToString("\n") { (k, v) -> "• $k: $v" }

        val rawBody = buildString {
            appendLine("${hit.category} — ${hit.title}")
            if (hlLines.isNotBlank()) {
                appendLine(hlLines)
            } else {
                appendLine(hit.snippet.take(220))
            }
        }.trim()

        val scrubbed = SilentByokSanitizer.scrubForExternalShare(rawBody, knownNames)
        return SafeShareDraft(
            title = hit.title,
            safeText = scrubbed.scrubbedText,
            maskedCount = scrubbed.redactedCount,
            categoriesMasked = scrubbed.categoriesFound
        )
    }

    private val OMIT_SHARE_KEYS = listOf(
        "password", "passcode", "pin", "otp", "pan", "aadhaar", "aadhar",
        "phone", "mobile", "email", "upi", "ifsc", "account", "card", "cvv", "chassis"
    )
    private val SENSITIVE_VALUE_REGEX = Regex(
        """\b[A-Z]{5}\d{4}[A-Z]\b|\b\d{4}[\s-]?\d{4}[\s-]?\d{4}\b|\b\d{10}\b|[A-Za-z0-9._%+-]+@[A-Za-z0-9.-]+\.[A-Za-z]{2,}|\b[A-Z]{4}0[A-Z0-9]{6}\b"""
    )

    /**
     * Builds a clean, natural WhatsApp-ready message containing ONLY non-sensitive fields.
     * ZERO "[REDACTED]" brackets, ZERO "Masked by Orbit" watermarks, ZERO robotic tokens.
     */
    fun buildNaturalShareDetails(hit: VaultSearchHit): String {
        val cleanFields = hit.highlights.filter { (k, v) ->
            val lk = k.lowercase()
            v.isNotBlank() &&
                OMIT_SHARE_KEYS.none { lk.contains(it) } &&
                !SENSITIVE_VALUE_REGEX.containsMatchIn(v)
        }
        return if (cleanFields.isNotEmpty()) {
            buildString {
                appendLine(hit.displayTitle)
                cleanFields.forEach { (k, v) -> appendLine("$k: ${v.trim()}") }
            }.trim()
        } else {
            val safeLines = hit.fullText.lines()
                .map { it.trim() }
                .filter { line ->
                    line.length in 3..80 &&
                        !SENSITIVE_VALUE_REGEX.containsMatchIn(line) &&
                        OMIT_SHARE_KEYS.none { line.lowercase().contains(it) }
                }
                .take(4)
            if (safeLines.isNotEmpty()) {
                "${hit.displayTitle}\n${safeLines.joinToString("\n")}".trim()
            } else {
                hit.displayTitle
            }
        }
    }
}
