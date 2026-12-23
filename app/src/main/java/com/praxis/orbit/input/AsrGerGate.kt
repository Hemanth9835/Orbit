package com.praxis.orbit.input

import com.praxis.orbit.execution.ContactMatch
import com.praxis.orbit.execution.NativeContactsReader
import java.util.Locale

data class AsrGerAssessment(
    val primaryText: String,
    val alternatives: List<String>,
    val confidence: Float?,
    val triggers: List<String>,
    val phoneticHints: List<ContactMatch>,
    val shouldBypassBlindFastAction: Boolean
) {
    fun buildGerContextBlock(): String {
        if (triggers.isEmpty() && phoneticHints.isEmpty()) return ""
        return buildString {
            appendLine("[Speech-to-Intent Verification (ASR Uncertainty Guard)]")
            confidence?.let { appendLine("ASR Confidence: ${"%.2f".format(Locale.US, it)}") }
            if (triggers.isNotEmpty()) {
                appendLine("Ambiguity Flags: ${triggers.joinToString(", ")}")
            }
            if (alternatives.size > 1) {
                appendLine(
                    "N-Best ASR Beams: " + alternatives.take(3).mapIndexed { idx, s -> "${idx + 1}) \"$s\"" }
                        .joinToString(" | ")
                )
            }
            if (phoneticHints.isNotEmpty()) {
                val listStr = phoneticHints.joinToString("; ") { c ->
                    val label = NativeContactsReader.cleanReadableName(c.displayName).ifBlank { c.displayName }
                    "$label (${c.phoneNumber})"
                }
                appendLine("Phonetic Contact Candidates: $listStr")
            }
            append(
                "Instruction: Reconcile ASR beams with phonetic contacts & calendar times. If a key time, contact, or core request is still unclear or garbled, ask ONE brief clarifying question instead of guessing or firing an unsure action."
            )
        }.trim()
    }
}

/**
 * Chapter 1 Generative Error Correction (GER) & Uncertainty Gate:
 * Detects low ASR confidence, N-best beam disagreement on times/entities, suspicious clock numbers
 * (e.g., "by 31" instead of "by 8:30"), or garbled ASR filler clusters so Orbit avoids blind fast-path
 * execution and hands structured ambiguity clues to Gemma 4.
 */
object AsrGerGate {

    private val SUSPICIOUS_PREP_NUMBER = Regex(
        """\b(?:at|by|for|around|before|after)\s+(\d{1,2})\b(?!\s*(?:am|pm|minutes?|mins?|hours?|hrs?|days?|%|:))""",
        RegexOption.IGNORE_CASE
    )
    private val TIME_OR_NUM_TOKEN = Regex("""\b\d{1,2}(?::\d{2})?\b""")
    private val GARBLE_COLLOCATION = Regex(
        """\b(?:when\s+i\s+hack|no\s+as\s+a\s+plant|yahan\s+hai|hack\s+for\s+again)\b""",
        RegexOption.IGNORE_CASE
    )

    fun assess(
        primaryText: String,
        alternatives: List<String> = emptyList(),
        confidence: Float? = null,
        phoneticHints: List<ContactMatch> = emptyList()
    ): AsrGerAssessment {
        val cleanPrimary = primaryText.trim()
        val cleanAlts = alternatives
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .ifEmpty { listOf(cleanPrimary) }
            .distinct()
            .take(3)

        val triggers = mutableListOf<String>()

        if (confidence != null && confidence > 0.0f && confidence < 0.68f) {
            triggers += "low_confidence"
        }

        // Detect suspicious bare number in a time slot (e.g. "by 31" -> likely misheard "by 8:30")
        val prepMatch = SUSPICIOUS_PREP_NUMBER.findAll(cleanPrimary)
        val hasBadClockNum = prepMatch.any { m ->
            val num = m.groupValues[1].toIntOrNull() ?: return@any false
            num == 0 || num > 23
        }
        if (hasBadClockNum) {
            triggers += "suspicious_time_number"
        }

        if (GARBLE_COLLOCATION.containsMatchIn(cleanPrimary)) {
            triggers += "garbled_phrase"
        }

        // Beam disagreement on numbers or proper tokens across N-best hypotheses
        if (cleanAlts.size >= 2) {
            val primaryNums = TIME_OR_NUM_TOKEN.findAll(cleanAlts.first()).map { it.value }.toSet()
            val altNumsDisagree = cleanAlts.drop(1).any { alt ->
                TIME_OR_NUM_TOKEN.findAll(alt).map { it.value }.toSet() != primaryNums
            }
            if (altNumsDisagree) {
                triggers += "beam_time_disagreement"
            } else {
                val primaryEntities = extractContentWords(cleanAlts.first()) - MINOR_STOPWORDS
                val altEntityDisagrees = cleanAlts.drop(1).any { alt ->
                    val altEntities = extractContentWords(alt) - MINOR_STOPWORDS
                    val diff = (altEntities - primaryEntities) + (primaryEntities - altEntities)
                    diff.any { it.length >= 4 }
                }
                if (altEntityDisagrees && (confidence == null || confidence < 0.80f)) {
                    triggers += "beam_entity_disagreement"
                }
            }
        }

        val bypassFast = triggers.any {
            it == "low_confidence" ||
                it == "suspicious_time_number" ||
                it == "garbled_phrase" ||
                it == "beam_time_disagreement"
        }

        return AsrGerAssessment(
            primaryText = cleanPrimary,
            alternatives = cleanAlts,
            confidence = confidence,
            triggers = triggers.distinct(),
            phoneticHints = phoneticHints,
            shouldBypassBlindFastAction = bypassFast
        )
    }

    private val MINOR_STOPWORDS = setOf(
        "what", "this", "that", "your", "with", "from", "have", "just", "they", "them",
        "been", "were", "said", "into", "about", "there", "here", "then", "also",
        "already", "previous", "could", "would", "should", "thank", "please", "return",
        "list", "schedule", "tomorrow", "today", "yesterday"
    )

    private fun extractContentWords(text: String): Set<String> = text
        .lowercase(Locale.ROOT)
        .split(Regex("""[\s.,!?;:"'()/\\]+"""))
        .filter { it.length >= 3 }
        .toSet()
}
