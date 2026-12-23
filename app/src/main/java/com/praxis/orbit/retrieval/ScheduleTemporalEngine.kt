package com.praxis.orbit.retrieval

import com.praxis.orbit.execution.NativeScheduleItem
import com.praxis.orbit.memory.LedgerCommitment
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Locale

enum class TemporalStatus {
    DONE,
    IN_PROGRESS,
    UPCOMING,
    ALL_DAY
}

data class TemporalScheduleEntry(
    val title: String,
    val startTime: LocalTime?,
    val endTime: LocalTime?,
    val startLabel: String,
    val endLabel: String,
    val status: TemporalStatus,
    val sourceKind: String
)

/**
 * Clock-aware temporal schedule intelligence shared by deterministic <50ms schedule queries
 * and Gemma 4 grounding prompts. Clearly separates already-done, in-progress, and upcoming
 * items in chronological order, and computes real remaining free windows.
 */
object ScheduleTemporalEngine {

    private val DISPLAY_TIME_FMT = DateTimeFormatter.ofPattern("h:mm a", Locale.US)
    private val PARSE_TIME_12 = Regex("""\b(1[0-2]|0?[1-9])(?::([0-5]\d))?\s*(am|pm)\b""", RegexOption.IGNORE_CASE)
    private val PARSE_TIME_24 = Regex("""\b([01]?\d|2[0-3]):([0-5]\d)\b""")

    fun parseTimeLabel(raw: String): LocalTime? {
        val text = raw.trim()
        if (text.isBlank() || text.equals("all day", ignoreCase = true)) return null
        PARSE_TIME_12.find(text)?.let { m ->
            val h12 = m.groupValues[1].toIntOrNull() ?: return null
            val min = m.groupValues[2].toIntOrNull() ?: 0
            val isPm = m.groupValues[3].equals("pm", ignoreCase = true)
            val h24 = when {
                isPm && h12 != 12 -> h12 + 12
                !isPm && h12 == 12 -> 0
                else -> h12
            }
            return LocalTime.of(h24, min)
        }
        PARSE_TIME_24.find(text)?.let { m ->
            val h24 = m.groupValues[1].toIntOrNull() ?: return null
            val min = m.groupValues[2].toIntOrNull() ?: return null
            return LocalTime.of(h24, min)
        }
        return null
    }

    fun classifyStatus(
        startTime: LocalTime?,
        endTime: LocalTime?,
        title: String,
        dayOffset: Long,
        completed: Boolean = false,
        nowTime: LocalTime = LocalTime.now()
    ): TemporalStatus {
        if (completed || dayOffset < 0L) return TemporalStatus.DONE
        if (dayOffset > 0L) return if (startTime == null) TemporalStatus.ALL_DAY else TemporalStatus.UPCOMING
        if (startTime == null) return TemporalStatus.ALL_DAY

        val nowMins = nowTime.hour * 60 + nowTime.minute
        val startMins = startTime.hour * 60 + startTime.minute
        if (nowMins < startMins) return TemporalStatus.UPCOMING

        val endMins = if (endTime != null) {
            val e = endTime.hour * 60 + endTime.minute
            if (e > startMins) e else startMins + estimateDurationMinutes(title)
        } else {
            startMins + estimateDurationMinutes(title)
        }
        return if (nowMins >= endMins) TemporalStatus.DONE else TemporalStatus.IN_PROGRESS
    }

    fun classifyCommitmentStatus(
        commitment: LedgerCommitment,
        nowTime: LocalTime = LocalTime.now()
    ): TemporalStatus {
        if (commitment.completed) return TemporalStatus.DONE
        val dayOffset = when {
            commitment.dateLabel.equals("Yesterday", ignoreCase = true) -> -1L
            commitment.dateLabel.equals("Tomorrow", ignoreCase = true) -> 1L
            commitment.dateLabel.isBlank() || commitment.dateLabel.equals("Today", ignoreCase = true) -> 0L
            else -> 1L
        }
        val parsed = parseTimeLabel(commitment.timeLabel)
        return classifyStatus(
            startTime = parsed,
            endTime = null,
            title = commitment.detail,
            dayOffset = dayOffset,
            completed = commitment.completed,
            nowTime = nowTime
        )
    }

    fun buildTemporalEntries(
        events: List<NativeScheduleItem>,
        commitments: List<LedgerCommitment>,
        dayOffset: Long,
        nowTime: LocalTime = LocalTime.now()
    ): List<TemporalScheduleEntry> {
        val out = mutableListOf<TemporalScheduleEntry>()
        val seenKeys = HashSet<String>()

        for (e in events) {
            val start = if (e.isAllDay) null else parseTimeLabel(e.startTimeLabel)
            val end = if (e.isAllDay) null else parseTimeLabel(e.endTimeLabel)
            val status = classifyStatus(start, end, e.title, dayOffset, completed = false, nowTime = nowTime)
            val key = "${start?.toString() ?: "allday"}|${e.title.lowercase(Locale.ROOT).take(24)}"
            if (seenKeys.add(key)) {
                out += TemporalScheduleEntry(
                    title = e.title.trim(),
                    startTime = start,
                    endTime = end,
                    startLabel = start?.format(DISPLAY_TIME_FMT) ?: e.startTimeLabel,
                    endLabel = end?.format(DISPLAY_TIME_FMT) ?: e.endTimeLabel,
                    status = status,
                    sourceKind = "Calendar"
                )
            }
        }

        for (c in commitments) {
            if (c.kind.equals("Note", ignoreCase = true)) continue
            val matchesDay = when (dayOffset) {
                -1L -> c.dateLabel.equals("Yesterday", ignoreCase = true)
                1L -> c.dateLabel.equals("Tomorrow", ignoreCase = true)
                else -> c.dateLabel.isBlank() || c.dateLabel.equals("Today", ignoreCase = true)
            }
            if (!matchesDay) continue
            val start = parseTimeLabel(c.timeLabel)
            val status = classifyStatus(start, null, c.detail, dayOffset, completed = c.completed, nowTime = nowTime)
            val key = "${start?.toString() ?: "allday"}|${c.detail.lowercase(Locale.ROOT).take(24)}"
            if (seenKeys.add(key)) {
                out += TemporalScheduleEntry(
                    title = c.detail.trim(),
                    startTime = start,
                    endTime = null,
                    startLabel = start?.format(DISPLAY_TIME_FMT) ?: c.timeLabel,
                    endLabel = "",
                    status = status,
                    sourceKind = c.kind
                )
            }
        }

        return out.sortedWith(
            compareBy<TemporalScheduleEntry> { it.startTime?.toSecondOfDay() ?: Int.MAX_VALUE }
                .thenBy { it.title.lowercase(Locale.ROOT) }
        )
    }

    fun formatSpokenScheduleAnswer(
        utterance: String,
        entries: List<TemporalScheduleEntry>,
        dayOffset: Long,
        nowTime: LocalTime = LocalTime.now()
    ): String {
        val dayLabel = when (dayOffset) {
            -1L -> "yesterday"
            1L -> "tomorrow"
            else -> "today"
        }
        if (entries.isEmpty()) {
            return "I don't see any calendar events or saved plans for $dayLabel."
        }
        if (dayOffset < 0L) {
            return "Yesterday you had ${entries.take(5).joinToString("; ") { formatEntryShort(it) }}."
        }
        if (dayOffset > 0L) {
            return "For tomorrow you have ${entries.take(5).joinToString("; ") { formatEntryShort(it) }}."
        }

        val lower = utterance.lowercase(Locale.ROOT)
        val nowStr = nowTime.format(DISPLAY_TIME_FMT)
        val done = entries.filter { it.status == TemporalStatus.DONE }
        val inProgress = entries.filter { it.status == TemporalStatus.IN_PROGRESS }
        val upcoming = entries.filter { it.status == TemporalStatus.UPCOMING || it.status == TemporalStatus.ALL_DAY }

        val asksFreeTime = lower.contains("free time") ||
            lower.contains("when am i free") ||
            lower.contains("when is it free") ||
            lower.contains("free slot") ||
            lower.contains("free to plan") ||
            lower.contains("plan a dinner") ||
            lower.contains("plan dinner") ||
            lower.contains("have dinner") ||
            lower.contains("plan lunch") ||
            lower.contains("have lunch")

        if (asksFreeTime) {
            return formatFreeTimeAnswer(lower, nowTime, nowStr, done, inProgress, upcoming)
        }

        val asksRemainingOnly = (lower.contains("left") || lower.contains("remaining") ||
            lower.contains("upcoming") || lower.contains("next") || lower.contains("rest of")) &&
            !lower.contains("complete") && !lower.contains("full")

        if (asksRemainingOnly) {
            val parts = mutableListOf<String>()
            if (inProgress.isNotEmpty()) {
                parts += "Happening right now: ${inProgress.joinToString("; ") { formatEntryShort(it) }}"
            }
            if (upcoming.isNotEmpty()) {
                parts += "Still left today: ${upcoming.take(4).joinToString("; ") { formatEntryShort(it) }}"
            } else if (inProgress.isEmpty()) {
                parts += "Nothing else is left today — the rest of your day is clear"
            }
            if (done.isNotEmpty()) {
                val doneLabel = done.take(3).joinToString("; ") { formatEntryShort(it) }
                parts += "Already done: $doneLabel"
            }
            return "It's $nowStr. ${parts.joinToString(". ")}."
        }

        // Complete / full schedule query: explicitly separate Done, In Progress, and Upcoming
        val sections = mutableListOf<String>()
        if (done.isNotEmpty()) {
            sections += "Already done: ${done.take(3).joinToString("; ") { formatEntryShort(it) }}"
        }
        if (inProgress.isNotEmpty()) {
            sections += "In progress now: ${inProgress.joinToString("; ") { formatEntryShort(it) }}"
        }
        if (upcoming.isNotEmpty()) {
            sections += "Still coming up: ${upcoming.take(4).joinToString("; ") { formatEntryShort(it) }}"
        } else if (inProgress.isEmpty()) {
            sections += "Nothing else left on your schedule for today"
        }
        return "It's $nowStr. ${sections.joinToString(". ")}."
    }

    private fun formatFreeTimeAnswer(
        lower: String,
        nowTime: LocalTime,
        nowStr: String,
        done: List<TemporalScheduleEntry>,
        inProgress: List<TemporalScheduleEntry>,
        upcoming: List<TemporalScheduleEntry>
    ): String {
        val timedUpcoming = upcoming.filter { it.startTime != null }
        val busyUntilMins = inProgress.maxOfOrNull { entry ->
            val s = entry.startTime!!
            val e = entry.endTime
            if (e != null) e.hour * 60 + e.minute else (s.hour * 60 + s.minute + estimateDurationMinutes(entry.title))
        } ?: (nowTime.hour * 60 + nowTime.minute)

        val windows = mutableListOf<String>()
        var cursorMins = busyUntilMins
        for (item in timedUpcoming) {
            val sMins = item.startTime!!.hour * 60 + item.startTime.minute
            if (sMins - cursorMins >= 30) {
                val fromStr = if (cursorMins == nowTime.hour * 60 + nowTime.minute) "now" else minutesToLabel(cursorMins)
                windows += "$fromStr to ${item.startLabel}"
            }
            val itemEnd = item.endTime?.let { it.hour * 60 + it.minute }
                ?: (sMins + estimateDurationMinutes(item.title))
            if (itemEnd > cursorMins) cursorMins = itemEnd
        }
        if (cursorMins < 22 * 60) {
            windows += "after ${minutesToLabel(cursorMins)}"
        }

        val mealHint = when {
            lower.contains("dinner") -> {
                val eveningBusyEnd = timedUpcoming
                    .filter { (it.startTime!!.hour * 60 + it.startTime.minute) in (18 * 60)..(21 * 60) }
                    .maxOfOrNull { it.endTime?.let { e -> e.hour * 60 + e.minute } ?: (it.startTime!!.hour * 60 + it.startTime.minute + estimateDurationMinutes(it.title)) }
                val suggested = when {
                    eveningBusyEnd != null && eveningBusyEnd < 21 * 60 + 30 -> "after ${minutesToLabel(eveningBusyEnd)}"
                    else -> "around 8:00 PM"
                }
                " For dinner, $suggested looks cleanest."
            }
            lower.contains("lunch") -> " For lunch, your next open slot after ${minutesToLabel(busyUntilMins)} works well."
            else -> ""
        }

        val doneBit = if (done.isNotEmpty()) "${done.size} earlier item${if (done.size > 1) "s are" else " is"} already done. " else ""
        val upcomingBit = if (timedUpcoming.isNotEmpty()) {
            "Still coming up: ${timedUpcoming.take(3).joinToString("; ") { formatEntryShort(it) }}. "
        } else ""
        val windowBit = if (windows.isNotEmpty()) {
            "You're free ${windows.take(3).joinToString(", ")}."
        } else {
            "Your remaining day looks clear."
        }
        return "It's $nowStr — $doneBit$upcomingBit$windowBit$mealHint".trim()
    }

    private fun estimateDurationMinutes(title: String): Int {
        val lower = title.lowercase(Locale.ROOT)
        return when {
            lower.contains("meeting") || lower.contains("presentation") || lower.contains("class") ||
                lower.contains("session") || lower.contains("interview") || lower.contains("dinner") ||
                lower.contains("lunch") -> 30
            else -> 15
        }
    }

    private fun formatEntryShort(entry: TemporalScheduleEntry): String =
        if (entry.startLabel.isNotBlank() && !entry.startLabel.equals("All day", ignoreCase = true)) {
            "${entry.startLabel} ${entry.title}"
        } else {
            entry.title
        }

    private fun minutesToLabel(totalMinutes: Int): String {
        val clamped = totalMinutes.coerceIn(0, 23 * 60 + 59)
        return LocalTime.of(clamped / 60, clamped % 60).format(DISPLAY_TIME_FMT)
    }
}
