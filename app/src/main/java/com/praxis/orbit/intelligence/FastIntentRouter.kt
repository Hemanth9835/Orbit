package com.praxis.orbit.intelligence

import com.praxis.orbit.models.TaskResponse

/**
 * Deterministic <5 ms fast-path router:
 * Handles clear local alarm, reminder, and meeting/schedule commands immediately
 * without waiting for 0.6B CPU decoding, while leaving complex/open prompts to Qwen3 0.6B.
 */
object FastIntentRouter {

    private val NEGATION_OR_COMPLAINT_GUARD = Regex(
        """\b(?:nahin|nahi|mat|don'?t\s+want|didn'?t\s+say|never\s+said|bola\s+maine|kaun\s+se|kya\s+hai|bevkuf|bewakoof|idiot|stupid|angry|free\s+time)\b""",
        RegexOption.IGNORE_CASE
    )

    fun routeOrNull(userInput: String): TaskResponse? {
        val cleaned = ChronosTemporalParser.normalizeInput(userInput)
        if (cleaned.isBlank() || cleaned.endsWith("?")) return null
        if (NEGATION_OR_COMPLAINT_GUARD.containsMatchIn(cleaned)) return null
        val lower = cleaned.lowercase()

        val hasTime = ChronosTemporalParser.extract24HourTime(cleaned) != null
        val hasDate = ChronosTemporalParser.extractDateText(cleaned) != null

        // Alarms REQUIRE a parsed time on fast-path so unparseable time phrases fall through to the SLM
        val isClearAlarm = (lower.contains("alarm") || lower.contains("wake me")) && hasTime
        val isClearReminder = (
            lower.contains("remind me") || lower.contains("reminder") ||
                lower.contains("don't forget") || lower.contains("dont forget")
            ) && (hasTime || hasDate)

        val isClearCalendarEvent = (
            lower.startsWith("meet ") || lower.startsWith("schedule ") ||
                lower.contains("meeting") || lower.contains("appointment") ||
                lower.contains("calendar") || lower.startsWith("book ")
            ) && (hasTime || hasDate)

        if (isClearAlarm || isClearReminder || isClearCalendarEvent) {
            return DeterministicTaskParser.parseOrNull(userInput)
        }
        return null
    }
}
