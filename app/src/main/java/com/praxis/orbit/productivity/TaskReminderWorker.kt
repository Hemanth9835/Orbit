package com.praxis.orbit.productivity

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.praxis.orbit.MainActivity
import java.time.Duration
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.util.concurrent.TimeUnit

internal object ReminderNotificationHelper {
    fun showNotification(context: Context, title: String, body: String) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) return
        }

        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                TaskReminderWorker.CHANNEL_ID,
                "Orbit Task Reminders",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
                setSound(android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM), null)
            }
            manager.createNotificationChannel(channel)
        }

        val tapIntent = Intent(context, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            context,
            (System.currentTimeMillis() % 100_000).toInt(),
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val alarmSound = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
            ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_NOTIFICATION)

        val notification = NotificationCompat.Builder(context, TaskReminderWorker.CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_popup_reminder)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(contentPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setSound(alarmSound)
            .setVibrate(longArrayOf(0, 500, 250, 500, 250, 500))
            .setAutoCancel(true)
            .build()

        runCatching {
            manager.notify((System.currentTimeMillis() % 100_000).toInt(), notification)
        }
    }
}

/**
 * Doze-aware BroadcastReceiver triggered by AlarmManager for timed reminders & future-dated alarms.
 */
class OrbitReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val title = intent.getStringExtra(TaskReminderWorker.KEY_TITLE) ?: "Orbit Reminder"
        val body = intent.getStringExtra(TaskReminderWorker.KEY_BODY) ?: "Scheduled reminder."
        ReminderNotificationHelper.showNotification(context.applicationContext, title, body)
    }
}

/**
 * WorkManager worker fallback that fires a local offline notification for TASK_ONLY reminders.
 */
class TaskReminderWorker(
    appContext: Context,
    params: WorkerParameters
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val title = inputData.getString(KEY_TITLE) ?: "Orbit Reminder"
        val body = inputData.getString(KEY_BODY) ?: "Scheduled task reminder."
        ReminderNotificationHelper.showNotification(applicationContext, title, body)
        return Result.success()
    }

    companion object {
        const val CHANNEL_ID = "orbit_task_reminders"
        const val KEY_TITLE = "task_title"
        const val KEY_BODY = "task_body"
    }
}

data class AlarmScheduleResult(
    val triggerAtMillis: Long,
    val requestCode: Int,
    val success: Boolean,
    val errorMessage: String? = null
)

object TaskReminderScheduler {

    private val DEFAULT_DATE_ONLY_REMINDER_TIME: LocalTime = LocalTime.of(9, 0)

    fun computeExactTimestamp(
        targetDate: LocalDate,
        targetTime: LocalTime,
        zoneId: ZoneId = ZoneId.systemDefault()
    ): Long {
        return ZonedDateTime.of(targetDate, targetTime, zoneId).toInstant().toEpochMilli()
    }

    fun computeDelayMinutes(
        targetDate: LocalDate?,
        targetTime: LocalTime?,
        now: ZonedDateTime = ZonedDateTime.now()
    ): Long {
        return when {
            targetDate != null && targetTime != null -> {
                val targetZoned = targetDate.atTime(targetTime).atZone(now.zone)
                Duration.between(now, targetZoned).toMinutes().coerceAtLeast(1L)
            }
            targetDate != null -> {
                val targetZoned = targetDate.atTime(DEFAULT_DATE_ONLY_REMINDER_TIME).atZone(now.zone)
                val effective = if (targetZoned.isAfter(now)) targetZoned else now.plusMinutes(15)
                Duration.between(now, effective).toMinutes().coerceAtLeast(1L)
            }
            targetTime != null -> {
                var candidate = now.toLocalDate().atTime(targetTime).atZone(now.zone)
                if (!candidate.isAfter(now)) {
                    candidate = candidate.plusDays(1)
                }
                Duration.between(now, candidate).toMinutes().coerceAtLeast(1L)
            }
            else -> 15L
        }
    }

    fun scheduleAlarmWithId(
        context: Context,
        title: String,
        body: String,
        targetDate: LocalDate,
        targetTime: LocalTime,
        alarmId: String,
        now: ZonedDateTime = ZonedDateTime.now(ZoneId.systemDefault())
    ): AlarmScheduleResult {
        val safeContext = context.applicationContext
        val triggerAtMillis = computeExactTimestamp(targetDate, targetTime, now.zone)
        val requestCode = Math.abs(alarmId.hashCode())

        if (triggerAtMillis <= System.currentTimeMillis()) {
            return AlarmScheduleResult(triggerAtMillis, requestCode, false, "Alarm time is in the past.")
        }

        val alarmManager = safeContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
        if (alarmManager != null) {
            val hasExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasExact) {
                return AlarmScheduleResult(triggerAtMillis, requestCode, false, "Exact alarm permission required in system settings.")
            }

            val intent = Intent(safeContext, OrbitReminderAlarmReceiver::class.java).apply {
                putExtra(TaskReminderWorker.KEY_TITLE, title)
                putExtra(TaskReminderWorker.KEY_BODY, body)
                putExtra("alarm_id", alarmId)
            }
            val pending = PendingIntent.getBroadcast(
                safeContext,
                requestCode,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val showIntent = PendingIntent.getActivity(
                safeContext,
                requestCode,
                Intent(safeContext, MainActivity::class.java).apply {
                    flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val alarmClockInfo = AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent)

            val scheduled = runCatching {
                alarmManager.setAlarmClock(alarmClockInfo, pending)
                true
            }.getOrDefault(false)

            return AlarmScheduleResult(triggerAtMillis, requestCode, scheduled, if (scheduled) null else "AlarmManager scheduling failed.")
        }

        return AlarmScheduleResult(triggerAtMillis, requestCode, false, "AlarmManager service unavailable.")
    }

    fun cancelAlarmById(context: Context, alarmId: String) {
        val safeContext = context.applicationContext
        val alarmManager = safeContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val requestCode = Math.abs(alarmId.hashCode())
        val intent = Intent(safeContext, OrbitReminderAlarmReceiver::class.java)
        val pending = PendingIntent.getBroadcast(
            safeContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        runCatching { alarmManager.cancel(pending) }
    }

    fun schedule(context: Context, title: String, body: String, delayMinutes: Long = 15L) {
        val now = ZonedDateTime.now()
        val targetDate = now.toLocalDate()
        val targetTime = now.toLocalTime().plusMinutes(delayMinutes)
        val alarmId = java.util.UUID.randomUUID().toString()
        val res = scheduleAlarmWithId(context, title, body, targetDate, targetTime, alarmId, now)
        if (!res.success) {
            val data = Data.Builder()
                .putString(TaskReminderWorker.KEY_TITLE, title)
                .putString(TaskReminderWorker.KEY_BODY, body)
                .build()

            val request = OneTimeWorkRequestBuilder<TaskReminderWorker>()
                .setInitialDelay(delayMinutes.coerceAtLeast(0L), TimeUnit.MINUTES)
                .setInputData(data)
                .build()

            WorkManager.getInstance(context.applicationContext).enqueue(request)
        }
    }

    fun scheduleFor(
        context: Context,
        title: String,
        body: String,
        targetDate: LocalDate?,
        targetTime: LocalTime?,
        now: ZonedDateTime = ZonedDateTime.now()
    ): Long {
        if (targetDate != null && targetTime != null) {
            val alarmId = java.util.UUID.randomUUID().toString()
            scheduleAlarmWithId(context, title, body, targetDate, targetTime, alarmId, now)
        }
        return computeDelayMinutes(targetDate, targetTime, now)
    }
}
