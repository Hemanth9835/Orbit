package com.praxis.orbit.call

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import com.praxis.orbit.MainActivity
import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.personalization.UserPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import org.json.JSONArray
import org.json.JSONObject

/**
 * Schedules daily Morning & Night "Orbit Calls Me" check-ins AND per-reminder proactive
 * incoming calls using Doze-exempt AlarmManager.setAlarmClock().
 */
object OrbitCallScheduler {

    private const val REQ_MORNING_CALL = 7701
    private const val REQ_NIGHT_CALL = 7702
    private const val PREFS_SLOTS = "orbit_scheduled_reminder_slots"
    private const val KEY_SLOTS = "slots_json"

    private val EXPLICIT_RING_REGEX = Regex(
        """\b(?:call\s+me|ring\s+me|phone\s+me|wake\s+me(?:\s+up)?|orbit\s+call)\b""",
        RegexOption.IGNORE_CASE
    )

    fun shouldRingExplicitly(title: String, rawUserPrompt: String = ""): Boolean {
        val combined = "$title $rawUserPrompt".trim()
        if (combined.isBlank()) return false
        return EXPLICIT_RING_REGEX.containsMatchIn(combined)
    }

    fun scheduleReminderCall(
        context: Context,
        title: String,
        hour: Int,
        minute: Int,
        dayOffset: Int = 0,
        contactName: String? = null,
        contactNumber: String? = null,
        replacesQuery: String = "",
        ringExplicitly: Boolean = shouldRingExplicitly(title)
    ): String {
        val cleanHour = hour.coerceIn(0, 23)
        val cleanMin = minute.coerceIn(0, 59)
        val cleanOffset = dayOffset.coerceIn(0, 30)
        val timeLabel = LocalTime.of(cleanHour, cleanMin)
            .format(DateTimeFormatter.ofPattern("h:mm a", Locale.US))
        val cleanTitle = title.trim().ifBlank { "Scheduled reminder" }

        if (replacesQuery.isNotBlank()) {
            cancelMatchingReminderCalls(context, timeLabel = timeLabel, query = replacesQuery)
        } else {
            cancelMatchingReminderCalls(context, timeLabel = timeLabel, query = cleanTitle, requireTopicMatch = true)
        }

        val triggerAtMillis = computeNextTriggerMillis(cleanHour, cleanMin, dayOffset = cleanOffset)
        val reqCode = 8000 + ("$cleanOffset:${cleanTitle.lowercase(Locale.ROOT)}:$cleanHour:$cleanMin".hashCode() and 0x0FFF)
        recordSlot(
            context = context.applicationContext,
            reqCode = reqCode,
            hour = cleanHour,
            minute = cleanMin,
            timeLabel = timeLabel,
            title = cleanTitle,
            dayOffset = cleanOffset,
            triggerAtMillis = triggerAtMillis,
            contactName = contactName,
            contactNumber = contactNumber,
            ringExplicitly = ringExplicitly
        )
        scheduleCallSlot(
            context = context.applicationContext,
            requestCode = reqCode,
            hour = cleanHour,
            minute = cleanMin,
            dayOffset = cleanOffset,
            reason = CallTriggerReason.REMINDER_CALL,
            reminderTitle = cleanTitle,
            reminderTimeLabel = timeLabel,
            contactName = contactName,
            contactNumber = contactNumber,
            ringExplicitly = ringExplicitly
        )
        return timeLabel
    }

    fun cancelMatchingReminderCalls(
        context: Context,
        timeLabel: String = "",
        query: String = "",
        requireTopicMatch: Boolean = false
    ): Int {
        val appCtx = context.applicationContext
        val alarmManager = appCtx.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return 0
        val prefs = appCtx.getSharedPreferences(PREFS_SLOTS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SLOTS, null) ?: return 0
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return 0

        val qTokens = query.lowercase(Locale.ROOT)
            .split(Regex("""[\s,.;:!?]+"""))
            .filter { it.length >= 3 && it !in setOf("call", "remind", "reminder", "for", "the", "and", "papers") }
            .toSet()
        val cleanTime = timeLabel.trim()

        val kept = JSONArray()
        var canceledCount = 0
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val slotReq = obj.optInt("reqCode", -1)
            val slotTitle = obj.optString("title", "")
            val slotTime = obj.optString("timeLabel", "")
            val slotContact = obj.optString("contactName", "")
            val combined = "$slotTitle $slotContact".lowercase(Locale.ROOT)

            val matchesTime = cleanTime.isNotBlank() && slotTime.equals(cleanTime, ignoreCase = true)
            val matchesQuery = qTokens.isNotEmpty() && qTokens.any { combined.contains(it) }
            val shouldCancel = when {
                requireTopicMatch -> matchesTime && matchesQuery
                qTokens.isNotEmpty() && cleanTime.isNotBlank() -> matchesTime || matchesQuery
                qTokens.isNotEmpty() -> matchesQuery
                cleanTime.isNotBlank() -> matchesTime
                else -> false
            }

            if (shouldCancel && slotReq > 0) {
                val intent = Intent(appCtx, OrbitIncomingCallReceiver::class.java).apply {
                    action = OrbitIncomingCallReceiver.ACTION_INCOMING_ORBIT_CALL
                }
                val pending = PendingIntent.getBroadcast(
                    appCtx,
                    slotReq,
                    intent,
                    PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
                )
                if (pending != null) {
                    runCatching { alarmManager.cancel(pending) }
                    runCatching { pending.cancel() }
                }
                canceledCount++
            } else {
                kept.put(obj)
            }
        }
        prefs.edit().putString(KEY_SLOTS, kept.toString()).apply()
        return canceledCount
    }

    private fun recordSlot(
        context: Context,
        reqCode: Int,
        hour: Int,
        minute: Int,
        timeLabel: String,
        title: String,
        dayOffset: Int,
        triggerAtMillis: Long,
        contactName: String?,
        contactNumber: String?,
        ringExplicitly: Boolean = false
    ) {
        val prefs = context.getSharedPreferences(PREFS_SLOTS, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString(KEY_SLOTS, "[]")) }.getOrElse { JSONArray() }
        val next = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optInt("reqCode", -1) != reqCode) next.put(obj)
        }
        next.put(
            JSONObject().apply {
                put("reqCode", reqCode)
                put("hour", hour)
                put("minute", minute)
                put("timeLabel", timeLabel)
                put("title", title)
                put("dayOffset", dayOffset)
                put("triggerAtMillis", triggerAtMillis)
                put("contactName", contactName.orEmpty())
                put("contactNumber", contactNumber.orEmpty())
                put("ringExplicitly", ringExplicitly)
            }
        )
        prefs.edit().putString(KEY_SLOTS, next.toString()).apply()
    }

    fun markReminderFired(context: Context, reqCode: Int) {
        if (reqCode <= 0) return
        val prefs = context.applicationContext.getSharedPreferences(PREFS_SLOTS, Context.MODE_PRIVATE)
        val arr = runCatching { JSONArray(prefs.getString(KEY_SLOTS, null) ?: return) }.getOrNull() ?: return
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            if (obj.optInt("reqCode", -1) != reqCode) kept.put(obj)
        }
        prefs.edit().putString(KEY_SLOTS, kept.toString()).apply()
    }

    fun rehydrateAllOnBoot(context: Context) {
        val appCtx = context.applicationContext
        syncDailySchedulesAsync(appCtx)
        val prefs = appCtx.getSharedPreferences(PREFS_SLOTS, Context.MODE_PRIVATE)
        val raw = prefs.getString(KEY_SLOTS, null) ?: return
        val arr = runCatching { JSONArray(raw) }.getOrNull() ?: return
        val nowMs = System.currentTimeMillis()
        val kept = JSONArray()
        for (i in 0 until arr.length()) {
            val obj = arr.optJSONObject(i) ?: continue
            val triggerAt = obj.optLong("triggerAtMillis", 0L)
            if (triggerAt <= nowMs - 60_000L) continue
            val reqCode = obj.optInt("reqCode", 0)
            val hour = obj.optInt("hour", -1)
            val minute = obj.optInt("minute", 0)
            val title = obj.optString("title", "Scheduled reminder")
            val timeLabel = obj.optString("timeLabel", "")
            val contactName = obj.optString("contactName", "").takeIf { it.isNotBlank() }
            val contactNumber = obj.optString("contactNumber", "").takeIf { it.isNotBlank() }
            val ringExplicitly = obj.optBoolean("ringExplicitly", false)
            if (reqCode > 0 && hour in 0..23) {
                scheduleCallSlotAtMillis(
                    context = appCtx,
                    requestCode = reqCode,
                    hour = hour,
                    minute = minute,
                    triggerAtMillis = maxOf(triggerAt, nowMs + 15_000L),
                    reason = CallTriggerReason.REMINDER_CALL,
                    reminderTitle = title,
                    reminderTimeLabel = timeLabel,
                    contactName = contactName,
                    contactNumber = contactNumber,
                    ringExplicitly = ringExplicitly
                )
                kept.put(obj)
            }
        }
        prefs.edit().putString(KEY_SLOTS, kept.toString()).apply()
    }

    fun syncDailySchedulesAsync(context: Context) {
        val appCtx = context.applicationContext
        CoroutineScope(Dispatchers.IO).launch {
            val prefs = runCatching { UserPreferencesStore(appCtx).preferencesFlow.first() }.getOrNull()
                ?: return@launch
            if (prefs.scheduledCallsEnabled) {
                scheduleCallSlot(
                    context = appCtx,
                    requestCode = REQ_MORNING_CALL,
                    hour = prefs.morningCallHour,
                    minute = prefs.morningCallMinute,
                    reason = CallTriggerReason.MORNING_CHECK_IN
                )
                scheduleCallSlot(
                    context = appCtx,
                    requestCode = REQ_NIGHT_CALL,
                    hour = prefs.nightCallHour,
                    minute = prefs.nightCallMinute,
                    reason = CallTriggerReason.NIGHT_REFLECTION
                )
            } else {
                cancelAllScheduledCalls(appCtx)
            }
        }
    }

    fun scheduleCallSlot(
        context: Context,
        requestCode: Int,
        hour: Int,
        minute: Int,
        reason: CallTriggerReason,
        reminderTitle: String? = null,
        reminderTimeLabel: String? = null,
        contactName: String? = null,
        contactNumber: String? = null,
        dayOffset: Int = 0,
        ringExplicitly: Boolean = reason != CallTriggerReason.REMINDER_CALL
    ) {
        val triggerAtMillis = computeNextTriggerMillis(hour, minute, dayOffset = dayOffset)
        scheduleCallSlotAtMillis(
            context = context,
            requestCode = requestCode,
            hour = hour,
            minute = minute,
            triggerAtMillis = triggerAtMillis,
            reason = reason,
            reminderTitle = reminderTitle,
            reminderTimeLabel = reminderTimeLabel,
            contactName = contactName,
            contactNumber = contactNumber,
            ringExplicitly = ringExplicitly
        )
    }

    fun canScheduleExactAlarms(context: Context): Boolean {
        val am = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return false
        return android.os.Build.VERSION.SDK_INT < android.os.Build.VERSION_CODES.S || am.canScheduleExactAlarms()
    }

    fun openBatteryOptimizationSettings(context: Context): Boolean {
        return runCatching {
            val intent = Intent(android.provider.Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(intent)
        }.isSuccess
    }

    fun openExactAlarmSettings(context: Context): Boolean {
        return if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
            runCatching {
                val intent = Intent(android.provider.Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                    data = android.net.Uri.parse("package:${context.packageName}")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                context.startActivity(intent)
            }.isSuccess
        } else {
            true
        }
    }

    fun scheduleCallSlotAtMillis(
        context: Context,
        requestCode: Int,
        hour: Int,
        minute: Int,
        triggerAtMillis: Long,
        reason: CallTriggerReason,
        reminderTitle: String? = null,
        reminderTimeLabel: String? = null,
        contactName: String? = null,
        contactNumber: String? = null,
        ringExplicitly: Boolean = reason != CallTriggerReason.REMINDER_CALL
    ) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return

        val alarmIntent = Intent(context, OrbitIncomingCallReceiver::class.java).apply {
            action = OrbitIncomingCallReceiver.ACTION_INCOMING_ORBIT_CALL
            putExtra(OrbitIncomingCallReceiver.EXTRA_CALL_REASON, reason.name)
            putExtra(OrbitIncomingCallReceiver.EXTRA_HOUR, hour)
            putExtra(OrbitIncomingCallReceiver.EXTRA_MINUTE, minute)
            putExtra(OrbitIncomingCallReceiver.EXTRA_REQ_CODE, requestCode)
            putExtra(OrbitIncomingCallReceiver.EXTRA_SCHEDULED_AT_MILLIS, triggerAtMillis)
            putExtra(OrbitIncomingCallReceiver.EXTRA_RING_EXPLICITLY, ringExplicitly)
            if (!reminderTitle.isNullOrBlank()) {
                putExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TITLE, reminderTitle)
            }
            if (!reminderTimeLabel.isNullOrBlank()) {
                putExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TIME_LABEL, reminderTimeLabel)
            }
            if (!contactName.isNullOrBlank()) {
                putExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NAME, contactName)
            }
            if (!contactNumber.isNullOrBlank()) {
                putExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NUMBER, contactNumber)
            }
        }
        val pending = PendingIntent.getBroadcast(
            context,
            requestCode,
            alarmIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val showIntent = PendingIntent.getActivity(
            context,
            requestCode + 20_000,
            Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(OrbitIncomingCallReceiver.EXTRA_CALL_REASON, reason.name)
                if (!reminderTitle.isNullOrBlank()) {
                    putExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TITLE, reminderTitle)
                }
                if (!reminderTimeLabel.isNullOrBlank()) {
                    putExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TIME_LABEL, reminderTimeLabel)
                }
                if (!contactName.isNullOrBlank()) {
                    putExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NAME, contactName)
                }
                if (!contactNumber.isNullOrBlank()) {
                    putExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NUMBER, contactNumber)
                }
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val hasExact = canScheduleExactAlarms(context)
        var mode = "exact_clock"
        if (hasExact) {
            val clockOk = runCatching {
                val info = AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent)
                alarmManager.setAlarmClock(info, pending)
                true
            }.getOrElse { err ->
                com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(
                    context,
                    "ALARM_CLOCK_FAILED | req=$requestCode | reason=$reason | err=${err.message}"
                )
                false
            }
            if (!clockOk) {
                mode = "exact_idle"
                val exactIdleOk = runCatching {
                    alarmManager.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
                    true
                }.getOrElse { err ->
                    com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(
                        context,
                        "ALARM_EXACT_IDLE_FAILED | req=$requestCode | reason=$reason | err=${err.message}"
                    )
                    false
                }
                if (!exactIdleOk) {
                    mode = "inexact_idle"
                    runCatching {
                        alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
                    }
                }
            }
        } else {
            mode = "inexact_no_exact_perm"
            com.praxis.orbit.telemetry.OrbitEvalLogger.logWarn(
                context,
                "ALARM_EXACT_PERM_MISSING | req=$requestCode | reason=$reason | title=${reminderTitle.orEmpty()}"
            )
            runCatching {
                alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pending)
            }
        }
        com.praxis.orbit.telemetry.OrbitEvalLogger.log(
            context,
            "ALARM_SCHEDULED | req=$requestCode | reason=$reason | at=${"%02d:%02d".format(hour, minute)} | mode=$mode | exact=$hasExact"
        )
    }

    fun cancelAllScheduledCalls(context: Context) {
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        listOf(REQ_MORNING_CALL, REQ_NIGHT_CALL).forEach { reqCode ->
            val intent = Intent(context, OrbitIncomingCallReceiver::class.java).apply {
                action = OrbitIncomingCallReceiver.ACTION_INCOMING_ORBIT_CALL
            }
            val pending = PendingIntent.getBroadcast(
                context,
                reqCode,
                intent,
                PendingIntent.FLAG_NO_CREATE or PendingIntent.FLAG_IMMUTABLE
            )
            if (pending != null) {
                alarmManager.cancel(pending)
                pending.cancel()
            }
        }
    }

    internal fun computeNextTriggerMillis(
        hour: Int,
        minute: Int,
        nowMillis: Long = System.currentTimeMillis(),
        dayOffset: Int = 0
    ): Long {
        val cal = Calendar.getInstance().apply {
            timeInMillis = nowMillis
            if (dayOffset > 0) {
                add(Calendar.DAY_OF_YEAR, dayOffset.coerceAtMost(30))
            }
            set(Calendar.HOUR_OF_DAY, hour.coerceIn(0, 23))
            set(Calendar.MINUTE, minute.coerceIn(0, 59))
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
            if (dayOffset <= 0 && timeInMillis <= nowMillis + 10_000L) {
                add(Calendar.DAY_OF_YEAR, 1)
            }
        }
        return cal.timeInMillis
    }
}
