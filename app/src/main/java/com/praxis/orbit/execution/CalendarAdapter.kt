package com.praxis.orbit.execution

import android.Manifest
import android.content.ActivityNotFoundException
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.provider.CalendarContract
import androidx.core.content.ContextCompat
import com.praxis.orbit.orchestrator.ProposedTaskAction
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZoneOffset

sealed interface ActionExecutionResult {
    data class Launched(val message: String, val directWriteCompleted: Boolean = true) : ActionExecutionResult
    data class Unavailable(val reason: String) : ActionExecutionResult
}

/**
 * Calendar execution adapter for ORBIT v2:
 * - Inserts directly into the primary WRITABLE calendar when WRITE_CALENDAR is granted.
 * - Uses strict UTC midnight for ALL_DAY events as mandated by Android CalendarContract.Events.
 * - Falls back cleanly to Intent.ACTION_INSERT when direct write permission is unavailable.
 */
object CalendarAdapter {

    internal fun computeAllDayUtcBounds(date: LocalDate): Pair<Long, Long> {
        val startUtc = date.atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val endUtc = date.plusDays(1).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        return startUtc to endUtc
    }

    fun launchInsertEvent(
        context: Context,
        proposal: ProposedTaskAction,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): ActionExecutionResult {
        val date = proposal.resolvedDate
            ?: return ActionExecutionResult.Unavailable("Cannot add to Calendar: date is missing.")
        val startTime = proposal.resolvedStartTime

        val hasWriteCalendar = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.WRITE_CALENDAR
        ) == PackageManager.PERMISSION_GRANTED

        if (hasWriteCalendar) {
            val silentResult = insertSilently(context, proposal, date, startTime, zoneId)
            if (silentResult != null) return silentResult
        }

        val intent = Intent(Intent.ACTION_INSERT).apply {
            data = CalendarContract.Events.CONTENT_URI
            putExtra(CalendarContract.Events.TITLE, proposal.task.title)
            if (startTime != null) {
                val startMillis = date.atTime(startTime).atZone(zoneId).toInstant().toEpochMilli()
                val durationMin = (proposal.task.durationMinutes ?: 30).coerceAtLeast(1)
                val endMillis = startMillis + durationMin * 60_000L
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startMillis)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endMillis)
            } else {
                val (startUtc, endUtc) = computeAllDayUtcBounds(date)
                putExtra(CalendarContract.EXTRA_EVENT_ALL_DAY, true)
                putExtra(CalendarContract.EXTRA_EVENT_BEGIN_TIME, startUtc)
                putExtra(CalendarContract.EXTRA_EVENT_END_TIME, endUtc)
            }
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }

        return try {
            context.startActivity(intent)
            ActionExecutionResult.Launched(
                message = "Opened Calendar to review \"${proposal.task.title}\".",
                directWriteCompleted = false
            )
        } catch (_: ActivityNotFoundException) {
            ActionExecutionResult.Unavailable("No Calendar app found on this device.")
        } catch (se: SecurityException) {
            ActionExecutionResult.Unavailable("Calendar action denied by system: ${se.message}")
        }
    }

    private fun insertSilently(
        context: Context,
        proposal: ProposedTaskAction,
        date: LocalDate,
        startTime: LocalTime?,
        zoneId: ZoneId
    ): ActionExecutionResult? {
        return try {
            val calendarId = findPrimaryWritableCalendarId(context) ?: return null
            val values = ContentValues().apply {
                put(CalendarContract.Events.CALENDAR_ID, calendarId)
                put(CalendarContract.Events.TITLE, proposal.task.title)
                if (startTime != null) {
                    val startMillis = date.atTime(startTime).atZone(zoneId).toInstant().toEpochMilli()
                    val durationMin = (proposal.task.durationMinutes ?: 30).coerceAtLeast(1)
                    put(CalendarContract.Events.EVENT_TIMEZONE, zoneId.id)
                    put(CalendarContract.Events.DTSTART, startMillis)
                    put(CalendarContract.Events.DTEND, startMillis + durationMin * 60_000L)
                } else {
                    val (startUtc, endUtc) = computeAllDayUtcBounds(date)
                    put(CalendarContract.Events.EVENT_TIMEZONE, "UTC")
                    put(CalendarContract.Events.ALL_DAY, 1)
                    put(CalendarContract.Events.DTSTART, startUtc)
                    put(CalendarContract.Events.DTEND, endUtc)
                }
            }
            val uri = context.contentResolver.insert(CalendarContract.Events.CONTENT_URI, values)
            if (uri != null) {
                ActionExecutionResult.Launched(
                    message = "Added \"${proposal.task.title}\" to your calendar.",
                    directWriteCompleted = true
                )
            } else {
                null
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun findPrimaryWritableCalendarId(context: Context): Long? {
        val projection = arrayOf(CalendarContract.Calendars._ID)
        val selection = "${CalendarContract.Calendars.VISIBLE} = 1 AND " +
            "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}"
        context.contentResolver.query(
            CalendarContract.Calendars.CONTENT_URI,
            projection,
            selection,
            null,
            "${CalendarContract.Calendars.IS_PRIMARY} DESC"
        )?.use { cursor ->
            if (cursor.moveToFirst()) {
                return cursor.getLong(0)
            }
        }
        return null
    }
}
