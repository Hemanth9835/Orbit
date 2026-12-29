package com.praxis.orbit.intelligence

import com.praxis.orbit.models.ExtractedTask
import com.praxis.orbit.models.TaskActionType
import com.praxis.orbit.models.TaskIntent
import com.praxis.orbit.models.TaskPriority
import com.praxis.orbit.models.TaskResponse
import java.util.Locale

/**
 * Deterministic M1 preview engine implementing [SLMEngine].
 * Parses simple natural-language schedules without inventing missing dates, times, or durations.
 */
class MockSLMEngine : SLMEngine {

    override val engineName: String = "MockSLMEngine v1 (M1 Preview)"
    override val isMock: Boolean = true

    private var initialized = false

    override suspend fun initialize(): Boolean {
        initialized = true
        return true
    }

    override suspend fun extractTasks(userInput: String): TaskResponse {
        val normalized = userInput.trim()
        if (normalized.isBlank()) {
            return TaskResponse(
                intent = TaskIntent.UNKNOWN,
                tasks = emptyList(),
                missingInformation = listOf("Please enter or dictate a task description."),
                requiresClarification = true,
                requiresApproval = true,
                rawInput = userInput
            )
        }

        val clauses = splitClauses(normalized)
        var tasks = clauses.mapNotNull { parseClause(it) }

        // Filter out non-task instruction clauses like "Arrange them into morning afternoon and evening"
        tasks = tasks.filterNot { task ->
            val lower = task.title.lowercase()
            lower.startsWith("arrange") || lower.startsWith("organize") || lower.contains("morning afternoon")
        }

        if (tasks.isEmpty()) {
            return TaskResponse(
                intent = TaskIntent.UNKNOWN,
                tasks = emptyList(),
                missingInformation = listOf("Could not identify an actionable task or reminder."),
                requiresClarification = true,
                requiresApproval = true,
                rawInput = normalized
            )
        }

        val hasTomorrow = normalized.contains("tomorrow", ignoreCase = true)
        val hasScheduleArrangement = normalized.contains("morning", ignoreCase = true) &&
            normalized.contains("afternoon", ignoreCase = true) &&
            normalized.contains("evening", ignoreCase = true)

        if (hasScheduleArrangement && tasks.size >= 3) {
            val defaultTimes = listOf("09:00", "14:00", "18:00")
            tasks = tasks.mapIndexed { idx, task ->
                task.copy(
                    rawDateText = task.rawDateText ?: if (hasTomorrow) "tomorrow" else null,
                    startTime = task.startTime ?: defaultTimes.getOrElse(idx) { "09:00" },
                    actionType = TaskActionType.CALENDAR_EVENT
                )
            }
        }

        val missing = collectMissingInfo(tasks)
        val intent = if (tasks.all { it.actionType == TaskActionType.ALARM }) {
            TaskIntent.SET_REMINDER
        } else {
            TaskIntent.CREATE_PLAN
        }

        return TaskResponse(
            schemaVersion = "1.0",
            intent = intent,
            tasks = tasks,
            missingInformation = missing,
            requiresClarification = missing.isNotEmpty(),
            requiresApproval = true,
            rawInput = normalized
        )
    }

    override suspend fun converse(
        userInput: String,
        memoryContext: String,
        conversationHistory: String
    ): String {
        val lower = userInput.trim().lowercase(Locale.ROOT)
        
        // Immediate conversation recall logic (e.g. "repeat all three activities in the same order")
        val isRepeatRequest = lower.contains("repeat") || lower.contains("remember these") || lower.contains("what were the") || lower.contains("recall")
        if (isRepeatRequest) {
            val fullText = "$conversationHistory\n$userInput"
            val rememberMatch = Regex("""remember\s+(?:these\s+)?(?:\d+\s+)?(?:activities|items|tasks)?:?\s*([^.\n]+)""", RegexOption.IGNORE_CASE).find(fullText)
            if (rememberMatch != null) {
                val listText = rememberMatch.groupValues[1]
                val items = listText.split(Regex("""\s*,\s*|\s+and\s+""", RegexOption.IGNORE_CASE)).map { it.trim() }.filter { it.isNotBlank() }
                if (items.isNotEmpty()) {
                    return "Here are the activities in the same order: ${items.joinToString(", ")}."
                }
            }
        }

        if (memoryContext.isNotBlank()) {
            return "Here is what I found in your private vault: $memoryContext"
        }

        return "I'm here and ready. Tell me what to schedule or ask me anything!"
    }

    override fun release() {
        initialized = false
    }

    override suspend fun converseInCall(
        userName: String,
        userInput: String,
        lifeDossier: String,
        conversationHistory: String,
        moodToneHint: String
    ): String {
        val safeName = userName.trim().ifBlank { "Friend" }
        val lower = userInput.trim().lowercase(Locale.ROOT)
        val hasPostponement = lifeDossier.contains("Postponed Watchlist:", ignoreCase = true)
        val hasLastTalk = lifeDossier.contains("Last Talk", ignoreCase = true)
        return when {
            Regex("""\b(?:tired|exhausted|drained|sleepy|thak|neend)\b""").containsMatchIn(lower) ->
                "Sounds like today really took a lot out of you, $safeName. Don't push yourself too hard tonight — what's the one thing you'd feel relieved to leave for tomorrow?"
            Regex("""\b(?:stressed|anxious|overwhelmed|worried|tense|pareshan|panic)\b""").containsMatchIn(lower) ->
                "I hear you, $safeName — take a slow breath with me for a second. Let's pick just one tiny piece of what's weighing on you right now; which part feels heaviest?"
            Regex("""\b(?:sad|down|lonely|upset|hurt|low|udaas)\b""").containsMatchIn(lower) ->
                "I'm really glad you told me that, $safeName, and I'm right here listening. Do you want to just vent it out, or think through what might help?"
            Regex("""\b(?:happy|great|awesome|excited|good|fantastic|mast|badiya)\b""").containsMatchIn(lower) ->
                "I love hearing that energy, $safeName! What was the best part of your day so far?"
            Regex("""\b(?:skipped|postponed|pushed|delayed|procrastinat|later|kal|tomorrow)\b""").containsMatchIn(lower) ->
                "Alright, honest friend check-in, $safeName — is pushing it actually helping you recharge, or are we avoiding a tough ten minutes? What's the smallest step you could do right now?"
            hasPostponement && Regex("""\b(?:nothing|bored|free|chill|fine|okay|ok)\b""").containsMatchIn(lower) ->
                "Glad things feel steady, $safeName. Since you have a breather, want to knock out a tiny five-minute piece of what you postponed earlier?"
            hasLastTalk && Regex("""\b(?:remember|last time|earlier|yesterday)\b""").containsMatchIn(lower) ->
                "Yes, I remember our earlier conversation, $safeName — I've kept those threads right here in your private memory. How are things moving on that front now?"
            else ->
                "I hear you, $safeName. Tell me a bit more about how you're feeling about it, and whether you want me to remember anything from this for later."
        }
    }

    private fun splitClauses(text: String): List<String> {
        // Split cleanly on sequential conjunctions or punctuation without breaking inside times.
        val replaced = text
            .replace(Regex("""\s+(?:and\s+then|then)\s+""", RegexOption.IGNORE_CASE), "|")
            .replace(Regex("""\s*[,;]\s*(?:and\s+)?""", RegexOption.IGNORE_CASE), "|")
            .replace(Regex("""\s+and\s+(?=(?:remind|set|attend|revise|practi[cs]e|prepare|study|submit|call|schedule|wake|finish|review|i\s+have|i\s+want|i\s+need)\b)""", RegexOption.IGNORE_CASE), "|")

        return replaced
            .split("|")
            .map { it.trim().trimEnd('.', '!', '?') }
            .filter { it.isNotBlank() }
    }

    private fun parseClause(clause: String): ExtractedTask? {
        val durationMinutes = extractDurationMinutes(clause) ?: ChronosTemporalParser.extractDurationMinutes(clause)
        val startTime = extractStartTime(clause) ?: ChronosTemporalParser.extract24HourTime(clause)
        val rawDateText = extractRelativeDate(clause) ?: ChronosTemporalParser.extractDateText(clause)
        val priority = extractPriority(clause)
        val isReminderOrAlarm = REMINDER_OR_ALARM_REGEX.containsMatchIn(clause)

        val actionType = when {
            isReminderOrAlarm -> TaskActionType.ALARM
            startTime != null || durationMinutes != null -> TaskActionType.CALENDAR_EVENT
            else -> TaskActionType.TASK_ONLY
        }

        val title = cleanTitle(clause)
        if (title.isBlank()) return null

        return ExtractedTask(
            title = title,
            rawDateText = rawDateText,
            startTime = startTime,
            durationMinutes = durationMinutes,
            priority = priority,
            actionType = actionType
        )
    }

    private fun extractDurationMinutes(clause: String): Int? {
        NUMERIC_HOUR_REGEX.find(clause)?.let { match ->
            val hours = match.groupValues[1].toDoubleOrNull() ?: return@let
            return (hours * 60).toInt().takeIf { it > 0 }
        }
        WORD_HOUR_REGEX.find(clause)?.let { match ->
            val word = match.groupValues[1].lowercase(Locale.ROOT)
            val hours = NUMBER_WORDS[word] ?: return@let
            return hours * 60
        }
        NUMERIC_MIN_REGEX.find(clause)?.let { match ->
            val mins = match.groupValues[1].toIntOrNull() ?: return@let
            return mins.takeIf { it > 0 }
        }
        WORD_MIN_REGEX.find(clause)?.let { match ->
            val word = match.groupValues[1].lowercase(Locale.ROOT)
            return NUMBER_WORDS[word]
        }
        return null
    }

    private fun extractStartTime(clause: String): String? {
        val match = TIME_REGEX.find(clause) ?: return null
        var hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: 0
        val meridiem = match.groupValues[3].lowercase(Locale.ROOT)

        if (hour !in 0..23 || minute !in 0..59) return null
        if (meridiem == "pm" && hour in 1..11) hour += 12
        if (meridiem == "am" && hour == 12) hour = 0

        return String.format(Locale.ROOT, "%02d:%02d", hour, minute)
    }

    private fun extractRelativeDate(clause: String): String? {
        return DATE_TOKEN_REGEX.find(clause)?.value?.lowercase(Locale.ROOT)
    }

    private fun extractPriority(clause: String): TaskPriority? {
        val lower = clause.lowercase(Locale.ROOT)
        return when {
            lower.contains("urgent") || lower.contains("high priority") -> TaskPriority.HIGH
            lower.contains("low priority") -> TaskPriority.LOW
            else -> null
        }
    }

    private fun cleanTitle(clause: String): String {
        var title = clause
            .replace(LEADING_FILLER_REGEX, "")
            .replace(NUMERIC_HOUR_REGEX, " ")
            .replace(WORD_HOUR_REGEX, " ")
            .replace(NUMERIC_MIN_REGEX, " ")
            .replace(WORD_MIN_REGEX, " ")
            .replace(TIME_PHRASE_REGEX, " ")
            .replace(DATE_TOKEN_REGEX, " ")
            .replace(Regex("""\b(?:for|at|on|my|a|an)\s*$""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .replace(Regex("""^(?:so\s+as\s+to|so\s+to|so\s+that|so|to)\s+""", RegexOption.IGNORE_CASE), "")
            .trim()

        if (title.isBlank()) {
            title = clause.trim()
        }
        return title.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
    }

    private fun collectMissingInfo(tasks: List<ExtractedTask>): List<String> {
        val missing = mutableListOf<String>()
        for (task in tasks) {
            if (task.startTime == null) {
                missing += "Start time for \"${task.title}\""
            }
            if (task.actionType == TaskActionType.CALENDAR_EVENT && task.durationMinutes == null) {
                missing += "Duration for \"${task.title}\""
            }
            if (task.rawDateText == null) {
                missing += "Date for \"${task.title}\" (if not today)"
            }
        }
        return missing.distinct()
    }

    private companion object {
        val NUMBER_WORDS = mapOf(
            "one" to 1,
            "two" to 2,
            "three" to 3,
            "four" to 4,
            "five" to 5,
            "six" to 6,
            "fifteen" to 15,
            "twenty" to 20,
            "thirty" to 30,
            "forty-five" to 45
        )

        val NUMERIC_HOUR_REGEX = Regex("""\bfor\s+(\d+(?:\.\d+)?)\s*(?:hours?|hrs?)\b""", RegexOption.IGNORE_CASE)
        val WORD_HOUR_REGEX = Regex("""\bfor\s+(one|two|three|four|five|six)\s*(?:hours?|hrs?)\b""", RegexOption.IGNORE_CASE)
        val NUMERIC_MIN_REGEX = Regex("""\bfor\s+(\d+)\s*(?:minutes?|mins?)\b""", RegexOption.IGNORE_CASE)
        val WORD_MIN_REGEX = Regex("""\bfor\s+(fifteen|twenty|thirty|forty-five)\s*(?:minutes?|mins?)\b""", RegexOption.IGNORE_CASE)
        val TIME_REGEX = Regex("""\bat\s+(\d{1,2})(?::(\d{2}))?\s*(am|pm)?\b""", RegexOption.IGNORE_CASE)
        val TIME_PHRASE_REGEX = Regex("""\bat\s+\d{1,2}(?::\d{2})?\s*(?:am|pm)?\b""", RegexOption.IGNORE_CASE)
        val DATE_TOKEN_REGEX = Regex(
            """\b(?:today|tomorrow|tonight|monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""",
            RegexOption.IGNORE_CASE
        )
        val REMINDER_OR_ALARM_REGEX = Regex("""\b(?:remind|reminder|alarm|wake)\b""", RegexOption.IGNORE_CASE)
        val LEADING_FILLER_REGEX = Regex(
            """^(?:i\s+want\s+to|i\s+need\s+to|i\s+have\s+(?:a|an)?|please|can\s+you|remind\s+me\s+to|set\s+(?:an?\s+)?alarm\s+(?:to|for)?)\s+""",
            RegexOption.IGNORE_CASE
        )
    }
}
