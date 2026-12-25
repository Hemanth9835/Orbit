package com.praxis.orbit.call

import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.Ringtone
import android.media.RingtoneManager
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.ContextCompat
import com.praxis.orbit.companion.CallTriggerReason

/**
 * Foreground Ringing Service that wakes a sleeping, locked phone at the exact alarm second,
 * holds a bounded PARTIAL_WAKE_LOCK, posts the full-screen CallStyle notification, and loops
 * a real ringtone + vibration for up to 45s (just like Phone/WhatsApp/Clock).
 */
class OrbitCallRingService : Service() {

    private var wakeLock: PowerManager.WakeLock? = null
    private var ringtone: Ringtone? = null
    private var vibrator: Vibrator? = null
    private val mainHandler = Handler(Looper.getMainLooper())
    private var timeoutRunnable: Runnable? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP_RING) {
            stopAllAndFinish()
            return START_NOT_STICKY
        }

        val reasonName = intent?.getStringExtra(OrbitIncomingCallReceiver.EXTRA_CALL_REASON)
            ?: CallTriggerReason.REMINDER_CALL.name
        val reason = runCatching { CallTriggerReason.valueOf(reasonName) }
            .getOrDefault(CallTriggerReason.REMINDER_CALL)
        val userName = intent?.getStringExtra(EXTRA_USER_NAME).orEmpty().ifBlank { "Friend" }
        val reminderTitle = intent?.getStringExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TITLE)
        val reminderTimeLabel = intent?.getStringExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TIME_LABEL)
        val contactName = intent?.getStringExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NAME)
        val contactNumber = intent?.getStringExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NUMBER)

        acquireRingWakeLock()

        val notification = OrbitIncomingCallReceiver.buildIncomingCallNotification(
            context = this,
            userName = userName,
            reason = reason,
            reminderTitle = reminderTitle,
            reminderTimeLabel = reminderTimeLabel,
            contactName = contactName,
            contactNumber = contactNumber
        )
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(
                    OrbitIncomingCallReceiver.NOTIFICATION_ID_INCOMING_CALL,
                    notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
                )
            } else {
                startForeground(OrbitIncomingCallReceiver.NOTIFICATION_ID_INCOMING_CALL, notification)
            }
        }.onFailure {
            OrbitIncomingCallReceiver.notifyIncomingCallFallback(this, notification)
        }

        startLoopingRingtone()
        startVibrationPattern()
        scheduleAutoTimeout(reminderTitle, reminderTimeLabel, contactName, reason)
        return START_NOT_STICKY
    }

    private fun acquireRingWakeLock() {
        runCatching {
            if (wakeLock?.isHeld == true) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager ?: return
            @Suppress("DEPRECATION")
            val wl = pm.newWakeLock(
                PowerManager.PARTIAL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE,
                "orbit:incoming_call_ring"
            ).apply {
                setReferenceCounted(false)
                acquire(55_000L)
            }
            wakeLock = wl
        }
    }

    private fun startLoopingRingtone() {
        runCatching { ringtone?.stop() }
        runCatching {
            val uri = RingtoneManager.getDefaultUri(RingtoneManager.TYPE_RINGTONE)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_ALARM)
                ?: RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION)
            val rt = RingtoneManager.getRingtone(applicationContext, uri)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                rt.audioAttributes = AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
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

    private fun startVibrationPattern() {
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            } ?: return
            vibrator = vib
            val pattern = longArrayOf(0L, 650L, 450L, 650L, 800L)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                vib.vibrate(VibrationEffect.createWaveform(pattern, 0))
            } else {
                @Suppress("DEPRECATION")
                vib.vibrate(pattern, 0)
            }
        }
    }

    private fun scheduleAutoTimeout(
        reminderTitle: String?,
        reminderTimeLabel: String?,
        contactName: String?,
        reason: CallTriggerReason
    ) {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        val r = Runnable {
            val label = when (reason) {
                CallTriggerReason.REMINDER_CALL -> listOfNotNull(reminderTimeLabel, contactName ?: reminderTitle)
                    .filter { it.isNotBlank() }
                    .joinToString(" • ")
                    .ifBlank { "Scheduled reminder" }
                CallTriggerReason.MORNING_CHECK_IN -> "Morning Check-In"
                CallTriggerReason.NIGHT_REFLECTION -> "Evening Wind-Down"
                else -> "Orbit Call"
            }
            OrbitIncomingCallReceiver.showMissedCallAfterTimeout(applicationContext, label)
            stopAllAndFinish()
        }
        timeoutRunnable = r
        mainHandler.postDelayed(r, RING_TIMEOUT_MS)
    }

    private fun stopAllAndFinish() {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        timeoutRunnable = null
        runCatching { ringtone?.stop() }
        ringtone = null
        runCatching { vibrator?.cancel() }
        vibrator = null
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
        }
        wakeLock = null
        runCatching { stopForeground(STOP_FOREGROUND_REMOVE) }
        stopSelf()
    }

    override fun onDestroy() {
        timeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        runCatching { ringtone?.stop() }
        runCatching { vibrator?.cancel() }
        runCatching { if (wakeLock?.isHeld == true) wakeLock?.release() }
        super.onDestroy()
    }

    companion object {
        const val ACTION_START_RING = "com.praxis.orbit.action.START_CALL_RING"
        const val ACTION_STOP_RING = "com.praxis.orbit.action.STOP_CALL_RING"
        const val EXTRA_USER_NAME = "orbit_ring_user_name"
        private const val RING_TIMEOUT_MS = 45_000L

        fun startRinging(
            context: Context,
            userName: String,
            reason: CallTriggerReason,
            reminderTitle: String? = null,
            reminderTimeLabel: String? = null,
            contactName: String? = null,
            contactNumber: String? = null
        ) {
            val intent = Intent(context, OrbitCallRingService::class.java).apply {
                action = ACTION_START_RING
                putExtra(EXTRA_USER_NAME, userName)
                putExtra(OrbitIncomingCallReceiver.EXTRA_CALL_REASON, reason.name)
                if (!reminderTitle.isNullOrBlank()) putExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TITLE, reminderTitle)
                if (!reminderTimeLabel.isNullOrBlank()) putExtra(OrbitIncomingCallReceiver.EXTRA_REMINDER_TIME_LABEL, reminderTimeLabel)
                if (!contactName.isNullOrBlank()) putExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NAME, contactName)
                if (!contactNumber.isNullOrBlank()) putExtra(OrbitIncomingCallReceiver.EXTRA_CONTACT_NUMBER, contactNumber)
            }
            runCatching {
                ContextCompat.startForegroundService(context.applicationContext, intent)
            }.onFailure {
                OrbitIncomingCallReceiver.showIncomingCallNotification(
                    context = context,
                    userName = userName,
                    reason = reason,
                    reminderTitle = reminderTitle,
                    reminderTimeLabel = reminderTimeLabel,
                    contactName = contactName,
                    contactNumber = contactNumber
                )
            }
        }

        fun stopRinging(context: Context) {
            runCatching {
                val intent = Intent(context.applicationContext, OrbitCallRingService::class.java).apply {
                    action = ACTION_STOP_RING
                }
                context.applicationContext.startService(intent)
            }
        }
    }
}
