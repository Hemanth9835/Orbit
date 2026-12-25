package com.praxis.orbit.intelligence

import com.praxis.orbit.models.TaskResponse

/**
 * Phase 1 Sub-Second Reflex Layer (< 20 ms deterministic Kotlin).
 *
 * Handles greetings, schedule queries ("Hi, how are you? What's on my day today?"),
 * mid-conversation time revisions ("Actually make it 6:00"), note lookups, and clear
 * alarm/calendar/note actions BEFORE touching the on-device SLM—eliminating 30-200s
 * CPU stalls and hallucinations on factual personal queries.
 */
sealed class ReflexResult {
    data class Greeting(val reply: String) : ReflexResult()

    data class ScheduleQuery(
        val includesGreeting: Boolean,
        val targetDateLabel: String // "today" | "tomorrow"
    ) : ReflexResult()

    data class TimeRevision(
        val newTime24h: String,
        val rawInput: String
    ) : ReflexResult()

    data class NoteQuery(
        val queryTopic: String,
        val rawInput: String
    ) : ReflexResult()

    data class FastAction(
        val response: TaskResponse
    ) : ReflexResult()

    data object OpenConversation : ReflexResult()
}

object ReflexRouter {

    private val GREETING_REGEX = Regex(
        """^(?:hi|hey|hello|yo|hiya|good\s+(?:morning|afternoon|evening)|how\s+are\s+you|what'?s\s+up)[\s,!?.]*$""",
        RegexOption.IGNORE_CASE
    )

    private val LEADING_GREETING_REGEX = Regex(
        """^(?:hi|hey|hello|good\s+(?:morning|afternoon|evening)|how\s+are\s+you)\b""",
        RegexOption.IGNORE_CASE
    )

    private val SCHEDULE_QUERY_REGEX = Regex(
        """\b(?:what(?:'s| is| are)\s+(?:on\s+)?my\s+(?:day|schedule|calendar|agenda|plan|reminders?|tasks?)|(?:check|show|list|tell\s+me)\s+(?:my|the)\s+(?:day|schedule|calendar|agenda|plan|meetings?|alarms?|reminders?|tasks?)|my\s+(?:schedule|reminders?|tasks?)\s+(?:for\s+)?(?:today|tomorrow)|what\s+(?:reminders?|tasks?)\s+do\s+i\s+have|what\s+do\s+i\s+have\s+(?:today|tomorrow)|anything\s+(?:planned|scheduled)\s+(?:for\s+)?(?:today|tomorrow)|any\s+reminders?\s*(?:today|tomorrow)?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val REVISION_REGEX = Regex(
        """\b(?:actually|instead|change\s+(?:it|that)|shift\s+(?:it|that)|move\s+(?:it|that)|make\s+(?:it|that))\b""",
        RegexOption.IGNORE_CASE
    )

    private val NOTE_QUERY_REGEX = Regex(
        """\b(?:what\s+did\s+i\s+(?:write|note)\s+(?:about|for|on)\s+|my\s+notes?\s+(?:about|on|for)\s+|find\s+(?:my\s+)?note\s+(?:about|on)\s+)(.+?)[?.!]*$""",
        RegexOption.IGNORE_CASE
    )

    fun route(userInput: String): ReflexResult {
        val trimmed = userInput.trim()
        if (trimmed.isBlank()) {
            return ReflexResult.Greeting("Hey. I'm right here—what's on your mind?")
        }

        val normalized = ChronosTemporalParser.normalizeInput(trimmed)
        val lower = normalized.lowercase()

        // 1. Schedule / Day Query (works even with "Hi, how are you? What's on my day today?")
        if (SCHEDULE_QUERY_REGEX.containsMatchIn(lower)) {
            val includesGreeting = LEADING_GREETING_REGEX.containsMatchIn(lower)
            val targetDate = if (lower.contains("tomorrow")) "tomorrow" else "today"
            return ReflexResult.ScheduleQuery(
                includesGreeting = includesGreeting,
                targetDateLabel = targetDate
            )
        }

        // 2. Pure Greeting (< 1 ms)
        if (GREETING_REGEX.matches(lower)) {
            return ReflexResult.Greeting(
                "Hey! I'm good—how are you actually feeling right now?"
            )
        }

        // 3. Mid-Conversation Time Revision ("Actually make it 6:00", "Shift that to 6 AM")
        if (REVISION_REGEX.containsMatchIn(lower)) {
            val newTime = ChronosTemporalParser.extract24HourTime(normalized)
            if (newTime != null) {
                return ReflexResult.TimeRevision(
                    newTime24h = newTime,
                    rawInput = trimmed
                )
            }
        }

        // 4. Note Recall ("What did I write about the pitch deck?")
        NOTE_QUERY_REGEX.find(trimmed)?.let { match ->
            val topic = match.groupValues.getOrNull(1)?.trim().orEmpty()
            if (topic.isNotBlank()) {
                return ReflexResult.NoteQuery(
                    queryTopic = topic,
                    rawInput = trimmed
                )
            }
        }

        // 5. Clear Alarm / Calendar / Reminder Action (< 5 ms)
        FastIntentRouter.routeOrNull(trimmed)?.let { fastAction ->
            return ReflexResult.FastAction(fastAction)
        }

        // 6. Open-ended conversation -> Warm Streaming Mind
        return ReflexResult.OpenConversation
    }
}
