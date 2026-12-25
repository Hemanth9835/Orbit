package com.praxis.orbit.call

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.app.Person
import androidx.core.content.ContextCompat
import com.praxis.orbit.MainActivity
import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.companion.ProactiveCompanionEngine
import com.praxis.orbit.memory.PersonalMemoryLedger
import com.praxis.orbit.personalization.UserPreferencesStore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import java.time.LocalTime

/**
 * Receives scheduled Morning / Night / Postponement call alarms and presents a native
 * Android Incoming Call notification (`NotificationCompat.CallStyle.forIncomingCall`)
 * with Answer and Decline actions, strictly respecting Quiet Hours.
 */
class OrbitIncomingCallReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action.orEmpty()
        val targetNotifId = intent.getIntExtra(EXTRA_NOTIFICATION_ID, NOTIFICATION_ID_INCOMING_CALL)
        if (action == ACTION_DECLINE_ORBIT_CALL) {
            OrbitCallRingService.stopRinging(context)
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_INCOMING_CALL)
            if (targetNotifId != NOTIFICATION_ID_INCOMING_CALL) {
                NotificationManagerCompat.from(context).cancel(targetNotifId)
            }
            return
        }
        if (action == ACTION_MARK_DONE) {
            OrbitCallRingService.stopRinging(context)
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_INCOMING_CALL)
            if (targetNotifId != NOTIFICATION_ID_INCOMING_CALL) {
                NotificationManagerCompat.from(context).cancel(targetNotifId)
            }
            val title = intent.getStringExtra(EXTRA_REMINDER_TITLE).orEmpty()
            val timeLabel = intent.getStringExtra(EXTRA_REMINDER_TIME_LABEL).orEmpty()
            if (title.isNotBlank() || timeLabel.isNotBlank()) {
                val pendingResult = goAsync()
                CoroutineScope(Dispatchers.IO).launch {
                    try {
                        PersonalMemoryLedger.shared(context.applicationContext)
                            .markCommitmentCompleted(query = title, timeLabel = timeLabel)
                        com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                            context,
                            "REMINDER_DONE | title=$title | time=$timeLabel"
                        )
                    } finally {
                        pendingResult.finish()
                    }
                }
            }
            return
        }
        if (action == ACTION_SNOOZE_REMINDER) {
            OrbitCallRingService.stopRinging(context)
            NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_INCOMING_CALL)
            if (targetNotifId != NOTIFICATION_ID_INCOMING_CALL) {
                NotificationManagerCompat.from(context).cancel(targetNotifId)
            }
            val title = intent.getStringExtra(EXTRA_REMINDER_TITLE) ?: "Scheduled reminder"
            val contactName = intent.getStringExtra(EXTRA_CONTACT_NAME)
            val contactNumber = intent.getStringExtra(EXTRA_CONTACT_NUMBER)
            val ringExplicitly = intent.getBooleanExtra(EXTRA_RING_EXPLICITLY, false)
            val snoozed = LocalTime.now().plusMinutes(15)
            OrbitCallScheduler.scheduleReminderCall(
                context = context.applicationContext,
                title = title,
                hour = snoozed.hour,
                minute = snoozed.minute,
                contactName = contactName,
                contactNumber = contactNumber,
                ringExplicitly = ringExplicitly
            )
            return
        }

        // Hold a short partial wake lock immediately so Deep Doze cannot freeze the CPU mid-dispatch!
        val receiverWakeLock = runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            @Suppress("DEPRECATION")
            pm?.newWakeLock(
                android.os.PowerManager.PARTIAL_WAKE_LOCK or android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP,
                "orbit:alarm_dispatch"
            )?.apply {
                setReferenceCounted(false)
                acquire(15_000L)
            }
        }.getOrNull()

        val reasonName = intent.getStringExtra(EXTRA_CALL_REASON) ?: CallTriggerReason.MORNING_CHECK_IN.name
        val reason = runCatching { CallTriggerReason.valueOf(reasonName) }
            .getOrDefault(CallTriggerReason.MORNING_CHECK_IN)
        val reqCode = intent.getIntExtra(EXTRA_REQ_CODE, 0)
        val scheduledHour = intent.getIntExtra(EXTRA_HOUR, -1)
        val scheduledMinute = intent.getIntExtra(EXTRA_MINUTE, 0)
        val scheduledAtMillis = intent.getLongExtra(EXTRA_SCHEDULED_AT_MILLIS, 0L)
        val reminderTitle = intent.getStringExtra(EXTRA_REMINDER_TITLE)
        val reminderTimeLabel = intent.getStringExtra(EXTRA_REMINDER_TIME_LABEL)
        val contactName = intent.getStringExtra(EXTRA_CONTACT_NAME)
        val contactNumber = intent.getStringExtra(EXTRA_CONTACT_NUMBER)
        val ringExplicitly = intent.getBooleanExtra(
            EXTRA_RING_EXPLICITLY,
            reason != CallTriggerReason.REMINDER_CALL
        )

        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val nowMs = System.currentTimeMillis()
                val driftMs = if (scheduledAtMillis > 0L) (nowMs - scheduledAtMillis) else 0L
                val driftMin = (driftMs / 60_000L).coerceAtLeast(0L)
                val prefs = runCatching { UserPreferencesStore(context).preferencesFlow.first() }.getOrNull()
                val userName = prefs?.userName ?: "Friend"

                if (reason != CallTriggerReason.REMINDER_CALL && prefs?.scheduledCallsEnabled != true) {
                    return@launch
                }

                // Always mark fired / reschedule daily slot for tomorrow FIRST so tomorrow isn't lost on skip/defer
                if (reason == CallTriggerReason.REMINDER_CALL) {
                    OrbitCallScheduler.markReminderFired(context, reqCode)
                } else if (reqCode in listOf(7701, 7702) && scheduledHour in 0..23) {
                    OrbitCallScheduler.scheduleCallSlot(
                        context = context,
                        requestCode = reqCode,
                        hour = scheduledHour,
                        minute = scheduledMinute,
                        reason = reason
                    )
                }

                val decision = OrbitCallSessionGuard.evaluateIncomingCall(
                    reason = reason,
                    scheduledAtMillis = scheduledAtMillis,
                    nowMillis = nowMs,
                    orbitCallActive = OrbitCallSessionGuard.isOrbitCallActive,
                    externalCallActive = OrbitCallSessionGuard.isExternalPhoneCallActive(context),
                    lastCallEndedAtMillis = OrbitCallSessionGuard.lastCallEndedAtMs,
                    nowHour24 = LocalTime.now().hour,
                    quietHoursStart = prefs?.quietHoursStart ?: 23,
                    quietHoursEnd = prefs?.quietHoursEnd ?: 7
                )

                com.praxis.orbit.telemetry.OrbitEvalLogger.log(
                    context,
                    "ALARM_FIRED | req=$reqCode | reason=$reason | driftMin=$driftMin | decision=$decision | ring=$ringExplicitly | active=${OrbitCallSessionGuard.isOrbitCallActive}"
                )

                when (decision) {
                    IncomingCallDecision.RING_NOW -> {
                        if (reason == CallTriggerReason.REMINDER_CALL && !ringExplicitly) {
                            showQuietActionableReminderCard(
                                context = context,
                                notificationId = NOTIFICATION_ID_QUIET_BASE + (reqCode % 90),
                                reminderTitle = reminderTitle ?: "Scheduled reminder",
                                reminderTimeLabel = reminderTimeLabel,
                                contactName = contactName,
                                contactNumber = contactNumber
                            )
                        } else {
                            OrbitCallRingService.startRinging(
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
                    IncomingCallDecision.DEFER_BUSY_CALL -> {
                        val title = reminderTitle ?: "Scheduled reminder"
                        OrbitCallSessionGuard.enqueueDeferred(
                            DeferredReminderItem(
                                title = title,
                                timeLabel = reminderTimeLabel.orEmpty(),
                                contactName = contactName,
                                contactNumber = contactNumber,
                                reason = reason,
                                scheduledAtMillis = scheduledAtMillis
                            )
                        )
                        showQuietMissedOrDeferredNotification(
                            context = context,
                            notificationId = NOTIFICATION_ID_QUIET_BASE + (reqCode % 90),
                            title = "Reminder due during your call",
                            body = listOfNotNull(reminderTimeLabel, contactName ?: title).filter { it.isNotBlank() }.joinToString(" • ") +
                                " — saved quietly so I won't interrupt you."
                        )
                    }
                    IncomingCallDecision.MISSED_STALE_NOTIFY -> {
                        val label = when (reason) {
                            CallTriggerReason.REMINDER_CALL -> reminderTitle ?: "Scheduled reminder"
                            CallTriggerReason.MORNING_CHECK_IN -> "Morning Check-In"
                            CallTriggerReason.NIGHT_REFLECTION -> "Evening Wind-Down"
                            else -> "Orbit Check-In"
                        }
                        val timeBit = reminderTimeLabel?.takeIf { it.isNotBlank() }?.let { "$it " }.orEmpty()
                        showQuietMissedOrDeferredNotification(
                            context = context,
                            notificationId = NOTIFICATION_ID_QUIET_BASE + (reqCode % 90),
                            title = "Missed ${timeBit}reminder: $label",
                            body = "Delayed ${driftMin}m by phone battery saver. Enable Alarms & reminders for on-time calls."
                        )
                    }
                    IncomingCallDecision.SKIP_COALESCED_CHECKIN,
                    IncomingCallDecision.SKIP_QUIET_HOURS -> Unit
                }
            } finally {
                runCatching { if (receiverWakeLock?.isHeld == true) receiverWakeLock.release() }
                pendingResult.finish()
            }
        }
    }

    companion object {
        const val ACTION_INCOMING_ORBIT_CALL = "com.praxis.orbit.action.INCOMING_ORBIT_CALL"
        const val ACTION_DECLINE_ORBIT_CALL = "com.praxis.orbit.action.DECLINE_ORBIT_CALL"
        const val ACTION_SNOOZE_REMINDER = "com.praxis.orbit.action.SNOOZE_REMINDER"
        const val ACTION_MARK_DONE = "com.praxis.orbit.action.MARK_REMINDER_DONE"
        const val EXTRA_CALL_REASON = "orbit_call_reason"
        const val EXTRA_AUTO_ANSWER = "orbit_call_auto_answer"
        const val EXTRA_REQ_CODE = "orbit_call_req_code"
        const val EXTRA_HOUR = "orbit_call_hour"
        const val EXTRA_MINUTE = "orbit_call_minute"
        const val EXTRA_SCHEDULED_AT_MILLIS = "orbit_call_scheduled_at_ms"
        const val EXTRA_REMINDER_TITLE = "orbit_reminder_title"
        const val EXTRA_REMINDER_TIME_LABEL = "orbit_reminder_time_label"
        const val EXTRA_CONTACT_NAME = "orbit_contact_name"
        const val EXTRA_CONTACT_NUMBER = "orbit_contact_number"
        const val EXTRA_RING_EXPLICITLY = "orbit_ring_explicitly"
        const val EXTRA_NOTIFICATION_ID = "orbit_notification_id"

        private const val CHANNEL_ID = "orbit_incoming_calls_v2"
        private const val CHANNEL_ID_REMINDER_CARDS = "orbit_reminder_cards"
        private const val CHANNEL_ID_QUIET = "orbit_missed_reminders"
        const val NOTIFICATION_ID_INCOMING_CALL = 7700
        private const val NOTIFICATION_ID_QUIET_BASE = 7750

        fun buildIncomingCallNotification(
            context: Context,
            userName: String,
            reason: CallTriggerReason,
            reminderTitle: String? = null,
            reminderTimeLabel: String? = null,
            contactName: String? = null,
            contactNumber: String? = null
        ): android.app.Notification {
            ensureCallChannel(context)

            fun Intent.attachReminderExtras(autoAnswer: Boolean): Intent = apply {
                putExtra(EXTRA_CALL_REASON, reason.name)
                putExtra(EXTRA_AUTO_ANSWER, autoAnswer)
                if (!reminderTitle.isNullOrBlank()) putExtra(EXTRA_REMINDER_TITLE, reminderTitle)
                if (!reminderTimeLabel.isNullOrBlank()) putExtra(EXTRA_REMINDER_TIME_LABEL, reminderTimeLabel)
                if (!contactName.isNullOrBlank()) putExtra(EXTRA_CONTACT_NAME, contactName)
                if (!contactNumber.isNullOrBlank()) putExtra(EXTRA_CONTACT_NUMBER, contactNumber)
            }

            val fullScreenIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                attachReminderExtras(autoAnswer = false)
            }
            val fullScreenPending = PendingIntent.getActivity(
                context,
                7710,
                fullScreenIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val answerIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                attachReminderExtras(autoAnswer = true)
            }
            val answerPending = PendingIntent.getActivity(
                context,
                7711,
                answerIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val declineIntent = Intent(context, OrbitIncomingCallReceiver::class.java).apply {
                action = ACTION_DECLINE_ORBIT_CALL
            }
            val declinePending = PendingIntent.getBroadcast(
                context,
                7712,
                declineIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val subtitle = when (reason) {
                CallTriggerReason.MORNING_CHECK_IN -> "Morning Check-In for ${userName.ifBlank { "you" }}"
                CallTriggerReason.NIGHT_REFLECTION -> "Evening Wind-Down"
                CallTriggerReason.POSTPONEMENT_CHECK_IN -> "Gentle Accountability Check-In"
                CallTriggerReason.DECISION_FOLLOW_UP -> "Decision Follow-Up"
                CallTriggerReason.REMINDER_CALL -> listOfNotNull(reminderTimeLabel, contactName ?: reminderTitle)
                    .filter { it.isNotBlank() }
                    .joinToString(" • ")
                    .ifBlank { "Proactive Reminder Call" }
                CallTriggerReason.MANUAL_USER_CALL -> "Personal Companion Call"
            }

            val caller = Person.Builder()
                .setName("Orbit")
                .setImportant(true)
                .build()

            val snoozeIntent = Intent(context, OrbitIncomingCallReceiver::class.java).apply {
                action = ACTION_SNOOZE_REMINDER
                if (!reminderTitle.isNullOrBlank()) putExtra(EXTRA_REMINDER_TITLE, reminderTitle)
                if (!contactName.isNullOrBlank()) putExtra(EXTRA_CONTACT_NAME, contactName)
                if (!contactNumber.isNullOrBlank()) putExtra(EXTRA_CONTACT_NUMBER, contactNumber)
            }
            val snoozePending = PendingIntent.getBroadcast(
                context,
                7713,
                snoozeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val builder = NotificationCompat.Builder(context, CHANNEL_ID)
                .setSmallIcon(android.R.drawable.sym_action_call)
                .setContentTitle("Orbit is calling")
                .setContentText(subtitle)
                .setCategory(NotificationCompat.CATEGORY_CALL)
                .setPriority(NotificationCompat.PRIORITY_MAX)
                .setOngoing(true)
                .setAutoCancel(true)
                .setFullScreenIntent(fullScreenPending, true)
                .setStyle(
                    NotificationCompat.CallStyle.forIncomingCall(
                        caller,
                        declinePending,
                        answerPending
                    )
                )

            if (reason == CallTriggerReason.REMINDER_CALL) {
                builder.addAction(android.R.drawable.ic_popup_reminder, "Snooze 15m", snoozePending)
                if (!contactNumber.isNullOrBlank()) {
                    val dialIntent = Intent(Intent.ACTION_DIAL, android.net.Uri.parse("tel:$contactNumber")).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    val dialPending = PendingIntent.getActivity(
                        context,
                        7714,
                        dialIntent,
                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                    )
                    builder.addAction(android.R.drawable.sym_action_call, "Dial ${contactName ?: "Contact"}", dialPending)
                }
            }

            val notification = builder
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setTimeoutAfter(45_000L)
                .build()
            notification.flags = notification.flags or android.app.Notification.FLAG_INSISTENT
            return notification
        }

        fun showIncomingCallNotification(
            context: Context,
            userName: String,
            reason: CallTriggerReason,
            reminderTitle: String? = null,
            reminderTimeLabel: String? = null,
            contactName: String? = null,
            contactNumber: String? = null
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }
            val n = buildIncomingCallNotification(
                context, userName, reason, reminderTitle, reminderTimeLabel, contactName, contactNumber
            )
            notifyIncomingCallFallback(context, n)
        }

        fun notifyIncomingCallFallback(context: Context, notification: android.app.Notification) {
            runCatching {
                NotificationManagerCompat.from(context).notify(NOTIFICATION_ID_INCOMING_CALL, notification)
            }
        }

        fun showMissedCallAfterTimeout(context: Context, label: String) {
            showQuietMissedOrDeferredNotification(
                context = context,
                notificationId = NOTIFICATION_ID_QUIET_BASE + 95,
                title = "Missed Orbit call",
                body = "$label — tap to open Orbit and catch up."
            )
        }

        fun dismissIncomingNotification(context: Context) {
            OrbitCallRingService.stopRinging(context)
            runCatching {
                NotificationManagerCompat.from(context).cancel(NOTIFICATION_ID_INCOMING_CALL)
            }
        }

        private fun showQuietActionableReminderCard(
            context: Context,
            notificationId: Int,
            reminderTitle: String,
            reminderTimeLabel: String?,
            contactName: String?,
            contactNumber: String?
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                val ch = NotificationChannel(
                    CHANNEL_ID_REMINDER_CARDS,
                    "Orbit Reminders",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "On-time quiet reminder cards with Done, Call Me, and Snooze actions."
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    enableVibration(true)
                }
                manager.createNotificationChannel(ch)
            }

            val baseReq = notificationId * 10
            val doneIntent = Intent(context, OrbitIncomingCallReceiver::class.java).apply {
                action = ACTION_MARK_DONE
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(EXTRA_REMINDER_TITLE, reminderTitle)
                if (!reminderTimeLabel.isNullOrBlank()) putExtra(EXTRA_REMINDER_TIME_LABEL, reminderTimeLabel)
            }
            val donePending = PendingIntent.getBroadcast(
                context,
                baseReq + 1,
                doneIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val callMeIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_CALL_REASON, CallTriggerReason.REMINDER_CALL.name)
                putExtra(EXTRA_AUTO_ANSWER, true)
                putExtra(EXTRA_REMINDER_TITLE, reminderTitle)
                if (!reminderTimeLabel.isNullOrBlank()) putExtra(EXTRA_REMINDER_TIME_LABEL, reminderTimeLabel)
                if (!contactName.isNullOrBlank()) putExtra(EXTRA_CONTACT_NAME, contactName)
                if (!contactNumber.isNullOrBlank()) putExtra(EXTRA_CONTACT_NUMBER, contactNumber)
            }
            val callMePending = PendingIntent.getActivity(
                context,
                baseReq + 2,
                callMeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val snoozeIntent = Intent(context, OrbitIncomingCallReceiver::class.java).apply {
                action = ACTION_SNOOZE_REMINDER
                putExtra(EXTRA_NOTIFICATION_ID, notificationId)
                putExtra(EXTRA_REMINDER_TITLE, reminderTitle)
                putExtra(EXTRA_RING_EXPLICITLY, false)
                if (!contactName.isNullOrBlank()) putExtra(EXTRA_CONTACT_NAME, contactName)
                if (!contactNumber.isNullOrBlank()) putExtra(EXTRA_CONTACT_NUMBER, contactNumber)
            }
            val snoozePending = PendingIntent.getBroadcast(
                context,
                baseReq + 3,
                snoozeIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val tapIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
                putExtra(EXTRA_REMINDER_TITLE, reminderTitle)
                if (!reminderTimeLabel.isNullOrBlank()) putExtra(EXTRA_REMINDER_TIME_LABEL, reminderTimeLabel)
            }
            val tapPending = PendingIntent.getActivity(
                context,
                baseReq + 4,
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val body = listOfNotNull(
                reminderTimeLabel?.takeIf { it.isNotBlank() },
                contactName?.takeIf { it.isNotBlank() },
                contactNumber?.takeIf { it.isNotBlank() }
            ).joinToString(" • ").ifBlank { "Tap Call Me to talk it through with Orbit." }

            val notification = NotificationCompat.Builder(context, CHANNEL_ID_REMINDER_CARDS)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(reminderTitle)
                .setContentText(body)
                .setCategory(NotificationCompat.CATEGORY_REMINDER)
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
                .setContentIntent(tapPending)
                .setAutoCancel(true)
                .addAction(0, "Done", donePending)
                .addAction(0, "Call Me", callMePending)
                .addAction(0, "Snooze 15m", snoozePending)
                .build()
            runCatching {
                NotificationManagerCompat.from(context).notify(notificationId, notification)
            }
        }

        private fun showQuietMissedOrDeferredNotification(
            context: Context,
            notificationId: Int,
            title: String,
            body: String
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val granted = ContextCompat.checkSelfPermission(
                    context,
                    Manifest.permission.POST_NOTIFICATIONS
                ) == PackageManager.PERMISSION_GRANTED
                if (!granted) return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                val ch = NotificationChannel(
                    CHANNEL_ID_QUIET,
                    "Orbit Missed & Deferred Reminders",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "Quiet alerts for reminders delayed by battery saver or due during an active call."
                }
                manager.createNotificationChannel(ch)
            }
            val tapIntent = Intent(context, MainActivity::class.java).apply {
                flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP
            }
            val tapPending = PendingIntent.getActivity(
                context,
                notificationId,
                tapIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            val notification = NotificationCompat.Builder(context, CHANNEL_ID_QUIET)
                .setSmallIcon(android.R.drawable.ic_popup_reminder)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setContentIntent(tapPending)
                .setAutoCancel(true)
                .setPriority(NotificationCompat.PRIORITY_DEFAULT)
                .build()
            runCatching {
                NotificationManagerCompat.from(context).notify(notificationId, notification)
            }
        }

        private fun ensureCallChannel(context: Context) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager ?: return
                val ringUri = android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_RINGTONE)
                    ?: android.media.RingtoneManager.getDefaultUri(android.media.RingtoneManager.TYPE_ALARM)
                val audioAttrs = android.media.AudioAttributes.Builder()
                    .setUsage(android.media.AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                    .setContentType(android.media.AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build()
                val channel = NotificationChannel(
                    CHANNEL_ID,
                    "Orbit Incoming Calls",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "Ringing reminder and check-in calls from your offline Orbit companion."
                    enableVibration(true)
                    vibrationPattern = longArrayOf(0L, 650L, 450L, 650L)
                    lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
                    setSound(ringUri, audioAttrs)
                    runCatching { setBypassDnd(true) }
                }
                manager.createNotificationChannel(channel)
            }
        }
    }
}
