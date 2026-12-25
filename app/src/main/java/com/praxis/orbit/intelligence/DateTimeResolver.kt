package com.praxis.orbit.intelligence

import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter
import java.util.Locale

data class ResolvedDateTime(
    val date: LocalDate?,
    val startTime: LocalTime?,
    val missingFields: List<String>
)

/**
 * Deterministic java.time resolver for raw_date_text and startTime extracted by an SLMEngine.
 * Delegates flexible temporal parsing to [ChronosTemporalParser]. Never invents missing dates or times.
 */
object DateTimeResolver {

    private val TIME_24H = DateTimeFormatter.ofPattern("HH:mm", Locale.ROOT)

    fun resolve(
        rawDateText: String?,
        startTimeText: String?,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())
    ): ResolvedDateTime = resolve(
        rawDateText = rawDateText,
        startTimeText = startTimeText,
        now = now,
        requireDate = true,
        rawHintText = null
    )

    fun resolve(
        rawDateText: String?,
        startTimeText: String?,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault()),
        requireDate: Boolean = true,
        rawHintText: String? = null
    ): ResolvedDateTime {
        val resolvedDate = rawDateText?.let { parseDate(it, now.toLocalDate()) }
        var resolvedTime = startTimeText?.let {
            runCatching { LocalTime.parse(it.trim(), TIME_24H) }.getOrNull()
                ?: ChronosTemporalParser.parseFlexibleTime(it)
        }
        if (resolvedTime != null && !rawHintText.isNullOrBlank()) {
            resolvedTime = reconcileAmPmWithHint(resolvedTime, rawHintText)
        }

        val missing = mutableListOf<String>()
        if (requireDate && resolvedDate == null) missing += "Date"
        if (resolvedTime == null) missing += "Start time"

        return ResolvedDateTime(
            date = resolvedDate,
            startTime = resolvedTime,
            missingFields = missing
        )
    }

    /**
     * Guards against small-model 12h/24h drops (e.g. "3 PM" or "6 in the evening" emitted as "03:00"/"06:00").
     */
    internal fun reconcileAmPmWithHint(parsedTime: LocalTime, rawHintText: String): LocalTime =
        ChronosTemporalParser.reconcilePeriodHint(parsedTime, rawHintText)

    fun parseDate(rawDateText: String, today: LocalDate): LocalDate? =
        ChronosTemporalParser.parseLocalDate(rawDateText, today)
}
