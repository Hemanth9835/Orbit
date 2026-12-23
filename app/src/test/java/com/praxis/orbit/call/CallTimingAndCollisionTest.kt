package com.praxis.orbit.call

import com.praxis.orbit.companion.CallTriggerReason
import com.praxis.orbit.personalization.OrbitUserPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

class CallTimingAndCollisionTest {

    @Before
    fun setUp() {
        OrbitCallSessionGuard.resetForTests()
    }

    @Test
    fun twelvePmReminderDelayedToTwoPmBecomesMissedStaleInsteadOfRinging() {
        val scheduledAt = 1_800_000_000_000L
        val twoHoursLate = scheduledAt + (120L * 60_000L)
        val decision = OrbitCallSessionGuard.evaluateIncomingCall(
            reason = CallTriggerReason.REMINDER_CALL,
            scheduledAtMillis = scheduledAt,
            nowMillis = twoHoursLate,
            orbitCallActive = false,
            externalCallActive = false,
            lastCallEndedAtMillis = 0L,
            nowHour24 = 14
        )
        assertEquals(IncomingCallDecision.MISSED_STALE_NOTIFY, decision)
    }

    @Test
    fun nightSummaryAt933DuringActiveReminderCallIsCoalescedNotBargedIn() {
        val scheduledAt = 1_800_000_000_000L
        val decision = OrbitCallSessionGuard.evaluateIncomingCall(
            reason = CallTriggerReason.NIGHT_REFLECTION,
            scheduledAtMillis = scheduledAt,
            nowMillis = scheduledAt + (3L * 60_000L),
            orbitCallActive = true,
            externalCallActive = false,
            lastCallEndedAtMillis = 0L,
            nowHour24 = 21
        )
        assertEquals(IncomingCallDecision.SKIP_COALESCED_CHECKIN, decision)
    }

    @Test
    fun nightSummaryMinutesAfterReminderCallEndedRespectsCooldown() {
        val now = 1_800_000_600_000L
        val endedThreeMinAgo = now - (3L * 60_000L)
        val decision = OrbitCallSessionGuard.evaluateIncomingCall(
            reason = CallTriggerReason.NIGHT_REFLECTION,
            scheduledAtMillis = now,
            nowMillis = now,
            orbitCallActive = false,
            externalCallActive = false,
            lastCallEndedAtMillis = endedThreeMinAgo,
            nowHour24 = 21
        )
        assertEquals(IncomingCallDecision.SKIP_COALESCED_CHECKIN, decision)
    }

    @Test
    fun reminderDuringActiveOrbitOrExternalCallDefersQuietly() {
        val now = 1_800_000_000_000L
        val orbitBusy = OrbitCallSessionGuard.evaluateIncomingCall(
            reason = CallTriggerReason.REMINDER_CALL,
            scheduledAtMillis = now,
            nowMillis = now,
            orbitCallActive = true,
            externalCallActive = false,
            lastCallEndedAtMillis = 0L,
            nowHour24 = 18
        )
        val phoneBusy = OrbitCallSessionGuard.evaluateIncomingCall(
            reason = CallTriggerReason.REMINDER_CALL,
            scheduledAtMillis = now,
            nowMillis = now,
            orbitCallActive = false,
            externalCallActive = true,
            lastCallEndedAtMillis = 0L,
            nowHour24 = 18
        )
        assertEquals(IncomingCallDecision.DEFER_BUSY_CALL, orbitBusy)
        assertEquals(IncomingCallDecision.DEFER_BUSY_CALL, phoneBusy)
    }

    @Test
    fun onTimeReminderWhenIdleRingsNormally() {
        val scheduled = 1_800_000_000_000L
        val twoMinLate = scheduled + (2L * 60_000L)
        val decision = OrbitCallSessionGuard.evaluateIncomingCall(
            reason = CallTriggerReason.REMINDER_CALL,
            scheduledAtMillis = scheduled,
            nowMillis = twoMinLate,
            orbitCallActive = false,
            externalCallActive = false,
            lastCallEndedAtMillis = 0L,
            nowHour24 = 20
        )
        assertEquals(IncomingCallDecision.RING_NOW, decision)
    }

    @Test
    fun dailyCheckInDuringQuietHoursIsSkipped() {
        val now = 1_800_000_000_000L
        val decision = OrbitCallSessionGuard.evaluateIncomingCall(
            reason = CallTriggerReason.NIGHT_REFLECTION,
            scheduledAtMillis = now,
            nowMillis = now,
            orbitCallActive = false,
            externalCallActive = false,
            lastCallEndedAtMillis = 0L,
            nowHour24 = 23,
            quietHoursStart = 23,
            quietHoursEnd = 7
        )
        assertEquals(IncomingCallDecision.SKIP_QUIET_HOURS, decision)
    }

    @Test
    fun regularRemindersStayQuietAndOnlyExplicitCallRequestsRing() {
        assertTrue(OrbitCallScheduler.shouldRingExplicitly("Call me at 8 PM"))
        assertTrue(OrbitCallScheduler.shouldRingExplicitly("Flight check-in", "ring me at 6am for flight"))
        assertTrue(OrbitCallScheduler.shouldRingExplicitly("Wake me up for train"))
        assertTrue(OrbitCallScheduler.shouldRingExplicitly("Insurance check", "phone me tomorrow morning"))
        assertTrue(OrbitCallScheduler.shouldRingExplicitly("Orbit call about standup"))

        assertFalse(OrbitCallScheduler.shouldRingExplicitly("Buy groceries"))
        assertFalse(OrbitCallScheduler.shouldRingExplicitly("Send RC to Vinayak"))
        assertFalse(OrbitCallScheduler.shouldRingExplicitly("Call Mredhul"))
    }

    @Test
    fun dailyMorningAndNightCallsDefaultToOptInOff() {
        assertFalse(OrbitUserPreferences().scheduledCallsEnabled)
    }
}
