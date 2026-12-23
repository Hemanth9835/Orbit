package com.praxis.orbit.call

import android.content.Context
import android.media.AudioManager
import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.companion.ProactiveCompanionEngine

enum class IncomingCallDecision {
    RING_NOW,
    DEFER_BUSY_CALL,
    SKIP_COALESCED_CHECKIN,
    MISSED_STALE_NOTIFY,
    SKIP_QUIET_HOURS
}

data class DeferredReminderItem(
    val title: String,
    val timeLabel: String,
    val contactName: String?,
    val contactNumber: String?,
    val reason: CallTriggerReason,
    val scheduledAtMillis: Long
)

/**
 * Single Source of Truth for proactive call timing, drift checks, active-call collision
 * prevention, and daily check-in coalescing.
 *
 * Prevents:
 * 1) Stale ambush ringing (e.g., 12:00 PM reminder delayed until 2:00 PM by OS Doze/HyperOS).
 * 2) Call collisions (e.g., 9:33 PM Night Reflection barging into an active 9:30 PM reminder call).
 * 3) Interrupting active SIM/WhatsApp voice calls.
 */
object OrbitCallSessionGuard {

    const val MAX_ON_TIME_DRIFT_MS: Long = 15L * 60_000L          // 15 minutes max before treating as missed/stale
    const val CHECKIN_COOLDOWN_AFTER_CALL_MS: Long = 20L * 60_000L // 20 min cooldown before a separate daily check-in

    @Volatile
    var isOrbitCallActive: Boolean = false
        private set

    @Volatile
    var activeCallReason: CallTriggerReason? = null
        private set

    @Volatile
    var activeCallTitle: String? = null
        private set

    @Volatile
    var lastCallEndedAtMs: Long = 0L
        private set

    private val deferredLock = Any()
    private val deferredQueue = mutableListOf<DeferredReminderItem>()

    fun markCallActive(reason: CallTriggerReason, title: String? = null) {
        isOrbitCallActive = true
        activeCallReason = reason
        activeCallTitle = title
    }

    fun markCallEnded(nowMs: Long = System.currentTimeMillis()) {
        isOrbitCallActive = false
        activeCallReason = null
        activeCallTitle = null
        lastCallEndedAtMs = nowMs
    }

    fun enqueueDeferred(item: DeferredReminderItem) {
        synchronized(deferredLock) {
            deferredQueue.removeAll { it.title == item.title && it.timeLabel == item.timeLabel }
            deferredQueue.add(0, item)
            while (deferredQueue.size > 5) {
                deferredQueue.removeAt(deferredQueue.lastIndex)
            }
        }
    }

    fun consumeDeferred(): List<DeferredReminderItem> = synchronized(deferredLock) {
        val copy = deferredQueue.toList()
        deferredQueue.clear()
        copy
    }

    fun isExternalPhoneCallActive(context: Context): Boolean {
        return runCatching {
            val am = context.getSystemService(Context.AUDIO_SERVICE) as? AudioManager ?: return false
            am.mode == AudioManager.MODE_IN_CALL ||
                am.mode == AudioManager.MODE_IN_COMMUNICATION ||
                am.mode == AudioManager.MODE_RINGTONE
        }.getOrDefault(false)
    }

    fun isDailyCheckIn(reason: CallTriggerReason): Boolean =
        reason == CallTriggerReason.MORNING_CHECK_IN || reason == CallTriggerReason.NIGHT_REFLECTION

    /**
     * Pure-Kotlin decision gate testable in JVM unit tests.
     */
    fun evaluateIncomingCall(
        reason: CallTriggerReason,
        scheduledAtMillis: Long,
        nowMillis: Long,
        orbitCallActive: Boolean,
        externalCallActive: Boolean,
        lastCallEndedAtMillis: Long,
        nowHour24: Int,
        quietHoursStart: Int = 23,
        quietHoursEnd: Int = 7
    ): IncomingCallDecision {
        val dailyCheckIn = isDailyCheckIn(reason)

        // 1. Quiet hours apply strictly to unscheduled/daily check-ins
        if (dailyCheckIn && ProactiveCompanionEngine.isWithinQuietHours(nowHour24, quietHoursStart, quietHoursEnd)) {
            return IncomingCallDecision.SKIP_QUIET_HOURS
        }

        // 2. Never barge into an active Orbit call or SIM/WhatsApp call!
        if (orbitCallActive || externalCallActive) {
            return if (dailyCheckIn) {
                IncomingCallDecision.SKIP_COALESCED_CHECKIN
            } else {
                IncomingCallDecision.DEFER_BUSY_CALL
            }
        }

        // 3. Don't ring a redundant Morning/Night check-in minutes after another Orbit call just ended
        if (dailyCheckIn && lastCallEndedAtMillis > 0L && (nowMillis - lastCallEndedAtMillis) in 0L..CHECKIN_COOLDOWN_AFTER_CALL_MS) {
            return IncomingCallDecision.SKIP_COALESCED_CHECKIN
        }

        // 4. Drift check: NEVER ambush-ring 1–2 hours late pretending it's on time!
        if (scheduledAtMillis > 0L) {
            val driftMs = nowMillis - scheduledAtMillis
            if (driftMs > MAX_ON_TIME_DRIFT_MS) {
                return IncomingCallDecision.MISSED_STALE_NOTIFY
            }
        }

        return IncomingCallDecision.RING_NOW
    }

    internal fun resetForTests() {
        isOrbitCallActive = false
        activeCallReason = null
        activeCallTitle = null
        lastCallEndedAtMs = 0L
        synchronized(deferredLock) { deferredQueue.clear() }
    }
}
