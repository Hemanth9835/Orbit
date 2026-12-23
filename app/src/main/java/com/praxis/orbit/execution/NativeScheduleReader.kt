package com.praxis.orbit.execution

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

data class NativeScheduleItem(
    val title: String,
    val startTimeLabel: String,
    val endTimeLabel: String,
    val isAllDay: Boolean
)

/**
 * Phase 2: Fast (< 10 ms) 2-way native Android Calendar reader.
 * Powers on-the-fly schedule queries ("What's on my day today?") directly from CalendarContract.
 */
object NativeScheduleReader {

    private val timeFormatter = DateTimeFormatter.ofPattern("h:mm a", Locale.US)

    fun readEventsForDate(
        context: Context,
        date: LocalDate,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): List<NativeScheduleItem> {
        val hasRead = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED
        if (!hasRead) return emptyList()

        val startMillis = date.atStartOfDay(zoneId).toInstant().toEpochMilli()
        val endMillis = date.plusDays(1).atStartOfDay(zoneId).toInstant().toEpochMilli() - 1L

        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().let { builder ->
            ContentUris.appendId(builder, startMillis)
            ContentUris.appendId(builder, endMillis)
            builder.build()
        }

        val projection = arrayOf(
            CalendarContract.Instances.TITLE,
            CalendarContract.Instances.ALL_DAY,
            CalendarContract.Instances.BEGIN,
            CalendarContract.Instances.END
        )

        val items = mutableListOf<NativeScheduleItem>()
        try {
            context.contentResolver.query(
                uri,
                projection,
                null,
                null,
                "${CalendarContract.Instances.BEGIN} ASC"
            )?.use { cursor ->
                while (cursor.moveToNext()) {
                    val title = cursor.getString(0)?.takeIf { it.isNotBlank() } ?: "Untitled Event"
                    val isAllDay = cursor.getInt(1) == 1
                    val beginMs = cursor.getLong(2)
                    val endMs = cursor.getLong(3)
                    val startLabel = if (isAllDay) {
                        "All day"
                    } else {
                        Instant.ofEpochMilli(beginMs).atZone(zoneId).toLocalTime().format(timeFormatter)
                    }
                    val endLabel = if (isAllDay) {
                        ""
                    } else {
                        Instant.ofEpochMilli(endMs).atZone(zoneId).toLocalTime().format(timeFormatter)
                    }
                    items += NativeScheduleItem(
                        title = title,
                        startTimeLabel = startLabel,
                        endTimeLabel = endLabel,
                        isAllDay = isAllDay
                    )
                }
            }
        } catch (_: SecurityException) {
            return emptyList()
        }
        return items
    }
}
