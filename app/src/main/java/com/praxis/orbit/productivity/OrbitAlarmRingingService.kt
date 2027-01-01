package com.praxis.orbit.productivity

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.praxis.orbit.MainActivity

/**
 * Dedicated foreground ringing service for Orbit alarms that plays a continuous alarm ringtone,
 * acquires a partial wake lock, displays a high-priority notification with a "Stop Alarm" action,
 * and loops until explicitly stopped by the user.
 */
class OrbitAlarmRingingService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var ringtone: Ringtone? = null

    companion object {
        const val ACTION_STOP_ALARM = "com.praxis.orbit.action.STOP_ALARM"
        const val NOTIFICATION_ID_ALARM = 98124
        const val CHANNEL_ID_ALARM = "orbit_alarm_ringing_channel"

        private var activeAlarmId: String? = null

        fun stopAlarm(context: Context) {
            val intent = Intent(context, OrbitAlarmRingingService::class.java).apply {
                action = ACTION_STOP_ALARM
            }
            ContextCompat.startForegroundService(context, intent)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_ALARM) {
            stopPlaybackAndFinish()
            return START_NOT_STICKY
        }

        val title = intent?.getStringExtra(TaskReminderWorker.KEY_TITLE) ?: "Orbit Alarm"
        val body = intent?.getStringExtra(TaskReminderWorker.KEY_BODY) ?: "Alarm ringing."
        val alarmId = intent?.getStringExtra("alarm_id") ?: "default_alarm"

        // Handle duplicate triggers without creating multiple instances for the same alarm
        if (activeAlarmId == alarmId && ringtone != null) {
            return START_NOT_STICKY
        }
        activeAlarmId = alarmId

        acquireWakeLock()
        val notification = buildAlarmNotification(title, body)

        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    NOTIFICATION_ID_ALARM,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(NOTIFICATION_ID_ALARM, notification)
            }
        }.onFailure {
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
            manager?.notify(NOTIFICATION_ID_ALARM, notification)
        }

        startRingtonePlayback()
        return START_NOT_STICKY
    }

    private fun acquireWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "orbit:alarm_ringing_wakelock"
            ).apply {
                setReferenceCounted(false)
                acquire(60_000L)
            }
            wakeLock = wl
        }
    }

    private fun buildAlarmNotification(title: String, body: String): android.app.Notification {
        val manager = getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID_ALARM,
                "Orbit Alarm Ringing",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                enableVibration(true)
                setSound(null, null)
            }
            manager?.createNotificationChannel(channel)
        }

        val stopIntent = Intent(this, OrbitAlarmRingingService::class.java).apply {
            action = ACTION_STOP_ALARM
        }
        val stopPendingIntent = PendingIntent.getService(
            this,
            0,
            stopIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val tapIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPendingIntent = PendingIntent.getActivity(
            this,
            1,
            tapIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(this, CHANNEL_ID_ALARM)
            .setSmallIcon(android.R.drawable.ic_lock_idle_alarm)
            .setContentTitle(title)
            .setContentText(body)
            .setContentIntent(contentPendingIntent)
            .addAction(android.R.drawable.ic_menu_close_clear_cancel, "Stop Alarm", stopPendingIntent)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setOngoing(true)
            .setAutoCancel(false)
            .build()
    }

    private fun startRingtonePlayback() {
        runCatching { ringtone?.stop() }
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val rt = RingtoneManager.getRingtone(applicationContext, uri)
            if (rt != null) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                    rt.audioAttributes = AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_ALARM)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                    rt.isLooping = true
                }
                rt.play()
                ringtone = rt
            }
        }
    }

    private fun stopPlaybackAndFinish() {
        activeAlarmId = null
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { wakeLock?.release() }
        wakeLock = null
        stopForeground(true)
        stopSelf()
    }

    override fun onDestroy() {
        stopPlaybackAndFinish()
        super.onDestroy()
    }
}
