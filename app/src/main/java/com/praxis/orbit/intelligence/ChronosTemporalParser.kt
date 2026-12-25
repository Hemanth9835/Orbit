package com.praxis.orbit.intelligence

import com.praxis.orbit.models.TaskActionType
import java.time.DayOfWeek
import java.time.LocalDate
import java.time.LocalTime
import java.time.Month
import java.time.temporal.TemporalAdjusters
import java.util.Locale

data class TemporalExtraction(
    val rawDateText: String?,
    val startTime24h: String?,
    val durationMinutes: Int?
)

/**
 * Unified, deterministic temporal & title extraction engine for ORBIT v2.
 * Handles ordinals ("7th December", "12th of Dec"), year-qualified dates ("12 Dec 2026"),
 * numeric/ISO dates, dotted "a.m."/"p.m.", time-of-day phrases ("6 in the evening",
 * "noon", "midnight", "7 in the morning"), explicit durations, and clean title extraction.
 */
object ChronosTemporalParser {

    private const val MONTHS_PATTERN =
        "january|february|march|april|may|june|july|august|september|october|november|december|" +
            "jan|feb|mar|apr|jun|jul|aug|sep|sept|oct|nov|dec"

    private val dottedMeridiemRegex = Regex("""\b(a|p)\.\s*m\.?(?=\s|$|[,;!?])""", RegexOption.IGNORE_CASE)
    private val isoDateRegex = Regex("""\b(\d{4}-\d{2}-\d{2})\b""")
    private val slashDateRegex = Regex("""\b(\d{1,2})[/-](\d{1,2})(?:[/-](\d{2,4}))?\b""")
    private val dayMonthRegex = Regex(
        """\b(\d{1,2})(?:st|nd|rd|th)?\s+(?:of\s+)?($MONTHS_PATTERN)(?:,?\s+(\d{4}))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val monthDayRegex = Regex(
        """\b($MONTHS_PATTERN)\s+(\d{1,2})(?:st|nd|rd|th)?(?:,?\s+(\d{4}))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val weekdayRegex = Regex(
        """\b(?:(?:next|this)\s+)?(monday|tuesday|wednesday|thursday|friday|saturday|sunday)\b""",
        RegexOption.IGNORE_CASE
    )

    // Explicit am/pm or HH:mm time (requires colon or am/pm)
    private val explicitTimeRegex = Regex(
        """\b(\d{1,2})(?::(\d{2}))?\s*(am|pm)\b|\b([01]?\d|2[0-3]):([0-5]\d)\b""",
        RegexOption.IGNORE_CASE
    )

    // Natural time-of-day phrases: "6 in the evening", "7:30 in the morning", "10 at night", "evening 6", "6 o'clock"
    private val hourThenPeriodRegex = Regex(
        """\b(\d{1,2})(?::(\d{2}))?\s*(?:o'?clock\s*)?(?:in\s+the\s+|at\s+)?(morning|afternoon|evening|night)\b""",
        RegexOption.IGNORE_CASE
    )
    private val periodThenHourRegex = Regex(
        """\b(morning|afternoon|evening|night)\s+(?:at\s+)?(\d{1,2})(?::(\d{2}))?\b""",
        RegexOption.IGNORE_CASE
    )
    private val oclockRegex = Regex("""\b(\d{1,2})\s*o'?clock\b""", RegexOption.IGNORE_CASE)

    private val durationHoursRegex = Regex(
        """\b(?:for\s+)?(\d+(?:\.\d+)?)\s*(?:hours?|hrs?)\b""",
        RegexOption.IGNORE_CASE
    )
    private val durationMinutesRegex = Regex(
        """\b(?:for\s+)?(\d{1,3})\s*(?:minutes?|mins?)\b""",
        RegexOption.IGNORE_CASE
    )

    fun normalizeInput(raw: String): String {
        return raw.trim()
            .replace(dottedMeridiemRegex) { m -> "${m.groupValues[1].lowercase(Locale.ROOT)}m" }
            .replace(Regex("""\s+"""), " ")
            .trim()
    }

    fun extractAll(rawInput: String): TemporalExtraction {
        val norm = normalizeInput(rawInput)
        return TemporalExtraction(
            rawDateText = extractDateText(norm),
            startTime24h = extract24HourTime(norm),
            durationMinutes = extractDurationMinutes(norm)
        )
    }

    fun extractDateText(rawInput: String): String? {
        val norm = normalizeInput(rawInput)
        val lower = norm.lowercase(Locale.ROOT)
        if (lower.contains("day after tomorrow")) return "day after tomorrow"
        if (Regex("""\b(today|tonight)\b""").containsMatchIn(lower)) return "today"
        if (Regex("""\btomorrow\b""").containsMatchIn(lower)) return "tomorrow"
        isoDateRegex.find(norm)?.let { return it.groupValues[1] }
        dayMonthRegex.find(norm)?.let { return it.value }
        monthDayRegex.find(norm)?.let { return it.value }
        slashDateRegex.find(norm)?.let { match ->
            val a = match.groupValues[1].toIntOrNull() ?: return@let
            val b = match.groupValues[2].toIntOrNull() ?: return@let
            if (a in 1..31 && b in 1..12) return match.value
        }
        weekdayRegex.find(norm)?.let { return it.value }
        return null
    }

    fun extract24HourTime(rawInput: String): String? {
        val norm = normalizeInput(rawInput)
        val lower = norm.lowercase(Locale.ROOT)

        // 1. Explicit am/pm or HH:mm
        explicitTimeRegex.find(norm)?.let { m ->
            if (m.groupValues[3].isNotEmpty()) {
                val rawHour = m.groupValues[1].toIntOrNull() ?: return null
                val minute = m.groupValues[2].toIntOrNull() ?: 0
                val meridiem = m.groupValues[3].lowercase(Locale.ROOT)
                if (rawHour !in 1..12 || minute !in 0..59) return null
                val hour24 = when (meridiem) {
                    "pm" -> if (rawHour == 12) 12 else rawHour + 12
                    "am" -> if (rawHour == 12) 0 else rawHour
                    else -> rawHour
                }
                return "%02d:%02d".format(Locale.ROOT, hour24, minute)
            } else {
                val hour = m.groupValues[4].toIntOrNull() ?: return null
                val minute = m.groupValues[5].toIntOrNull() ?: return null
                if (hour in 0..23 && minute in 0..59) {
                    return "%02d:%02d".format(Locale.ROOT, hour, minute)
                }
            }
        }

        // 2. "6 in the evening", "7:30 in the morning", "10 at night"
        hourThenPeriodRegex.find(norm)?.let { m ->
            val rawHour = m.groupValues[1].toIntOrNull() ?: return null
            val minute = m.groupValues[2].toIntOrNull() ?: 0
            val period = m.groupValues[3].lowercase(Locale.ROOT)
            val hour24 = applyPeriod(rawHour, period) ?: return null
            if (minute !in 0..59) return null
            return "%02d:%02d".format(Locale.ROOT, hour24, minute)
        }

        // 3. "evening 6", "morning 7:30"
        periodThenHourRegex.find(norm)?.let { m ->
            val period = m.groupValues[1].lowercase(Locale.ROOT)
            val rawHour = m.groupValues[2].toIntOrNull() ?: return null
            val minute = m.groupValues[3].toIntOrNull() ?: 0
            val hour24 = applyPeriod(rawHour, period) ?: return null
            if (minute !in 0..59) return null
            return "%02d:%02d".format(Locale.ROOT, hour24, minute)
        }

        // 4. "noon" / "midnight"
        if (Regex("""\bnoon\b""").containsMatchIn(lower)) return "12:00"
        if (Regex("""\bmidnight\b""").containsMatchIn(lower)) return "00:00"

        // 5. "6 o'clock"
        oclockRegex.find(norm)?.let { m ->
            val rawHour = m.groupValues[1].toIntOrNull() ?: return null
            if (rawHour in 1..12) {
                val period = when {
                    lower.contains("evening") || lower.contains("night") || lower.contains("tonight") -> "evening"
                    lower.contains("afternoon") -> "afternoon"
                    lower.contains("morning") -> "morning"
                    else -> null
                }
                val hour24 = if (period != null) applyPeriod(rawHour, period) ?: rawHour else rawHour
                return "%02d:00".format(Locale.ROOT, hour24)
            }
        }

        return null
    }

    fun extractDurationMinutes(rawInput: String): Int? {
        val norm = normalizeInput(rawInput)
        durationHoursRegex.find(norm)?.let { m ->
            val hrs = m.groupValues[1].toDoubleOrNull() ?: return null
            val mins = (hrs * 60.0).toInt()
            if (mins in 1..1440) return mins
        }
        durationMinutesRegex.find(norm)?.let { m ->
            val mins = m.groupValues[1].toIntOrNull() ?: return null
            if (mins in 1..1440) return mins
        }
        return null
    }

    fun parseLocalDate(rawDateText: String, today: LocalDate): LocalDate? {
        val norm = normalizeInput(rawDateText).lowercase(Locale.ROOT)
        if (norm.isEmpty()) return null

        return when (norm) {
            "today", "tonight" -> today
            "tomorrow" -> today.plusDays(1)
            "day after tomorrow" -> today.plusDays(2)
            else -> runCatching { LocalDate.parse(norm) }.getOrNull()
                ?: parseMonthDayOrYear(norm, today)
                ?: parseSlashDate(norm, today)
                ?: parseWeekday(norm, today)
        }
    }

    fun parseFlexibleTime(rawTime: String): LocalTime? {
        val trimmed = rawTime.trim()
        runCatching { LocalTime.parse(trimmed) }.getOrNull()?.let { return it }
        val normalized24h = extract24HourTime(trimmed) ?: return null
        return runCatching { LocalTime.parse(normalized24h) }.getOrNull()
    }

    fun reconcilePeriodHint(parsedTime: LocalTime, rawHintText: String): LocalTime {
        val lower = normalizeInput(rawHintText).lowercase(Locale.ROOT)

        // Check natural period words if hour is in ambiguous 1..11 range
        val hasEveningOrNight = Regex("""\b(in\s+the\s+evening|evening|at\s+night|tonight|afternoon)\b""").containsMatchIn(lower)
        val hasMorning = Regex("""\b(in\s+the\s+morning|morning)\b""").containsMatchIn(lower)
        if (hasEveningOrNight && !hasMorning && parsedTime.hour in 1..11) {
            return parsedTime.plusHours(12)
        }

        val pmMatches = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*pm\b""").findAll(lower).toList()
        val amMatches = Regex("""\b(\d{1,2})(?::(\d{2}))?\s*am\b""").findAll(lower).toList()

        // Only reconcile if hint doesn't ambiguously contain both same-hour AM and PM
        if (pmMatches.size == 1 && amMatches.isEmpty()) {
            val h = pmMatches.first().groupValues[1].toIntOrNull()
            if (h != null && h in 1..11 && parsedTime.hour == h) {
                return parsedTime.plusHours(12)
            }
        }
        if (amMatches.size == 1 && pmMatches.isEmpty()) {
            val h = amMatches.first().groupValues[1].toIntOrNull()
            if (h == 12 && parsedTime.hour == 12) return parsedTime.minusHours(12)
            if (h != null && h in 1..11 && parsedTime.hour == h + 12) return parsedTime.minusHours(12)
        }
        return parsedTime
    }

    fun extractCleanTitle(rawInput: String, actionType: TaskActionType): String {
        var text = normalizeInput(rawInput)
            // Strip any leaked memory block defensively
            .replace(Regex("""\[Memory:.*]""", RegexOption.IGNORE_CASE), "")
            // Strip polite greetings
            .replace(Regex("""^(?:hello|hi|hey(?:\s+orbit)?|ok\s+orbit|orbit|please|can\s+you|could\s+you)\b[,!\s]*""", RegexOption.IGNORE_CASE), "")
            .trim()

        // Remove scheduling boilerplate based on action type
        text = when (actionType) {
            TaskActionType.ALARM -> text
                .replace(Regex("""\b(?:please\s+)?(?:set|create|add|put)\s+(?:an?\s+)?alarm(?:\s+for(?:\s+that)?)?\b""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""^(?:wake\s+me(?:\s+up)?(?:\s+at)?)\s*""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""^(?:i\s+have\s+(?:a|an)\s+)""", RegexOption.IGNORE_CASE), "")
            TaskActionType.CALENDAR_EVENT -> text
                .replace(Regex("""^(?:please\s+)?(?:set|schedule|create|add|book)\s+(?:an?\s+)?(?:calendar\s+)?""", RegexOption.IGNORE_CASE), "")
                .replace(Regex("""\b(?:to|on|in)\s+(?:my\s+)?calendar\b""", RegexOption.IGNORE_CASE), "")
            TaskActionType.TASK_ONLY -> text
                .replace(Regex("""^(?:please\s+)?(?:remind\s+me(?:\s+to)?|set\s+(?:a\s+)?reminder(?:\s+to|\s+for)?|don'?t\s+forget(?:\s+to)?|add\s+(?:a\s+)?(?:task|todo|note)(?:\s+to)?)\s*""", RegexOption.IGNORE_CASE), "")
        }

        // Remove matched temporal spans (dates, times, periods, durations)
        text = text
            .replace(isoDateRegex, "")
            .replace(dayMonthRegex, "")
            .replace(monthDayRegex, "")
            .replace(slashDateRegex, "")
            .replace(weekdayRegex, "")
            .replace(hourThenPeriodRegex, "")
            .replace(periodThenHourRegex, "")
            .replace(explicitTimeRegex, "")
            .replace(oclockRegex, "")
            .replace(durationHoursRegex, "")
            .replace(durationMinutesRegex, "")
            .replace(Regex("""\b(day\s+after\s+tomorrow|today|tomorrow|tonight|noon|midnight)\b""", RegexOption.IGNORE_CASE), "")
            // Strip dangling connectors & filler pronouns left after temporal removal
            .replace(Regex("""\b(for\s+that|that|at|on|for|in\s+the)\b""", RegexOption.IGNORE_CASE), " ")
            .replace(Regex("""\s+"""), " ")
            .trim()
            .replace(Regex("""^(?:so\s+as\s+to|so\s+to|so\s+that|so|to)\s+""", RegexOption.IGNORE_CASE), "")
            .trim(',', '.', ';', ':', '-', '!')
            .trim()

        val defaultTitle = when (actionType) {
            TaskActionType.ALARM -> "Alarm"
            TaskActionType.CALENDAR_EVENT -> "Meeting"
            TaskActionType.TASK_ONLY -> "Reminder"
        }
        return if (text.length >= 2) {
            text.replaceFirstChar { it.titlecase(Locale.ROOT) }.take(64)
        } else {
            defaultTitle
        }
    }

    private fun applyPeriod(rawHour: Int, period: String): Int? {
        if (rawHour !in 1..12) return null
        return when (period) {
            "morning" -> if (rawHour == 12) 0 else rawHour
            "afternoon" -> if (rawHour == 12) 12 else if (rawHour in 1..6) rawHour + 12 else rawHour
            "evening" -> if (rawHour in 1..11) rawHour + 12 else rawHour
            "night" -> when (rawHour) {
                12 -> 0
                in 1..4 -> rawHour
                in 5..11 -> rawHour + 12
                else -> rawHour
            }
            else -> rawHour
        }
    }

    private fun parseMonthDayOrYear(norm: String, today: LocalDate): LocalDate? {
        val cleaned = norm
            .replace(Regex("""(\d+)(st|nd|rd|th)\b"""), "$1")
            .replace(Regex("""\bof\b"""), " ")
            .replace(",", " ")
            .replace(Regex("""\s+"""), " ")
            .trim()

        val dayFirst = Regex("""^(\d{1,2})\s+([a-z]+)(?:\s+(\d{4}))?$""").matchEntire(cleaned)
        val monthFirst = Regex("""^([a-z]+)\s+(\d{1,2})(?:\s+(\d{4}))?$""").matchEntire(cleaned)
        val (dayStr, monthStr, yearStr) = when {
            dayFirst != null -> Triple(dayFirst.groupValues[1], dayFirst.groupValues[2], dayFirst.groupValues[3])
            monthFirst != null -> Triple(monthFirst.groupValues[2], monthFirst.groupValues[1], monthFirst.groupValues[3])
            else -> return null
        }

        val day = dayStr.toIntOrNull() ?: return null
        val month = MONTH_MAP[monthStr] ?: return null
        val explicitYear = yearStr.toIntOrNull()
        if (explicitYear != null) {
            return runCatching { LocalDate.of(explicitYear, month, day) }.getOrNull()
        }

        // Handle Feb 29 across leap years cleanly
        for (yearOffset in 0..4) {
            val candidate = runCatching { LocalDate.of(today.year + yearOffset, month, day) }.getOrNull() ?: continue
            if (!candidate.isBefore(today)) return candidate
        }
        return null
    }

    private fun parseSlashDate(norm: String, today: LocalDate): LocalDate? {
        val m = slashDateRegex.matchEntire(norm) ?: return null
        val day = m.groupValues[1].toIntOrNull() ?: return null
        val month = m.groupValues[2].toIntOrNull() ?: return null
        val rawYear = m.groupValues[3].toIntOrNull()
        val year = when {
            rawYear == null -> today.year
            rawYear < 100 -> 2000 + rawYear
            else -> rawYear
        }
        return runCatching {
            val candidate = LocalDate.of(year, month, day)
            if (rawYear == null && candidate.isBefore(today)) candidate.plusYears(1) else candidate
        }.getOrNull()
    }

    private fun parseWeekday(norm: String, today: LocalDate): LocalDate? {
        val isNext = norm.startsWith("next ")
        val dayToken = norm.removePrefix("next ").removePrefix("this ").trim()
        val targetDay = when (dayToken) {
            "monday", "mon" -> DayOfWeek.MONDAY
            "tuesday", "tue", "tues" -> DayOfWeek.TUESDAY
            "wednesday", "wed" -> DayOfWeek.WEDNESDAY
            "thursday", "thu", "thur", "thurs" -> DayOfWeek.THURSDAY
            "friday", "fri" -> DayOfWeek.FRIDAY
            "saturday", "sat" -> DayOfWeek.SATURDAY
            "sunday", "sun" -> DayOfWeek.SUNDAY
            else -> return null
        }
        return if (isNext) {
            today.with(TemporalAdjusters.next(targetDay))
        } else {
            today.with(TemporalAdjusters.nextOrSame(targetDay))
        }
    }

    private val MONTH_MAP = mapOf(
        "jan" to Month.JANUARY, "january" to Month.JANUARY,
        "feb" to Month.FEBRUARY, "february" to Month.FEBRUARY,
        "mar" to Month.MARCH, "march" to Month.MARCH,
        "apr" to Month.APRIL, "april" to Month.APRIL,
        "may" to Month.MAY,
        "jun" to Month.JUNE, "june" to Month.JUNE,
        "jul" to Month.JULY, "july" to Month.JULY,
        "aug" to Month.AUGUST, "august" to Month.AUGUST,
        "sep" to Month.SEPTEMBER, "sept" to Month.SEPTEMBER, "september" to Month.SEPTEMBER,
        "oct" to Month.OCTOBER, "october" to Month.OCTOBER,
        "nov" to Month.NOVEMBER, "november" to Month.NOVEMBER,
        "dec" to Month.DECEMBER, "december" to Month.DECEMBER
    )
}
