package com.praxis.orbit.execution

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId

/**
 * Read-only offline clash detector against Android's synced CalendarContract.Instances.
 * Uses strict half-open interval overlap (`eventBegin < reqEnd && eventEnd > reqStart`)
 * so adjacent back-to-back events (e.g., 12:00-13:00 and 13:00-14:00) are NOT flagged as clashes.
 */
object ExternalCalendarConflictReader {

    internal fun intervalsStrictlyOverlap(
        startA: Long,
        endA: Long,
        startB: Long,
        endB: Long
    ): Boolean = startA < endB && endA > startB

    fun findOverlappingEvents(
        context: Context,
        date: LocalDate,
        startTime: LocalTime,
        durationMinutes: Int,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<String> {
        val hasRead = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasRead) return emptyList()

        val startMillis = date.atTime(startTime).atZone(zoneId).toInstant().toEpochMilli()
        val endMillis = startMillis + durationMinutes.coerceAtLeast(1) * 60_000L

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().let { builder ->
            ContentUris.appendId(builder, startMillis)
            ContentUris.appendId(builder, endMillis)
            builder.build()
        }

        val conflicts = mutableListOf<String>()
        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END
        )
        try {
            context.contentResolver.query(uri, projection, null, null, null)?.use { cursor ->
                while (cursor.moveToNext()) {
                    val isAllDay = cursor.getInt(1) == 1
                    val eventBegin = cursor.getLong(2)
                    val eventEnd = cursor.getLong(3)
                    if (!isAllDay && intervalsStrictlyOverlap(eventBegin, eventEnd, startMillis, endMillis)) {
                        val title = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: "Calendar Event"
                        conflicts += "Clashes with synced calendar: \"$title\""
                    }
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return conflicts.distinct()
    }
}
