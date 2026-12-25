package com.praxis.orbit.call

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalTime

class ProactiveCallTriggerEngineTest {

    @Test
    fun `triggers pre-meeting check-in 15 minutes before meeting`() {
        val proposal = ProactiveCallTriggerEngine.evaluateOrNull(
            nowTime = LocalTime.of(17, 45),
            nowMs = 10_000_000L,
            lastProactiveCallMs = 0L,
            hasEarlyAlarmBefore7Am = false,
            minutesUntilNextMeeting = 15,
            hoursSinceLastInteraction = 1,
            lastDetectedMoodLow = false
        )
        assertNotNull(proposal)
        assertEquals("Pre-meeting check-in", proposal?.reasonTag)
    }

    @Test
    fun `triggers late-night check-in when early alarm is set`() {
        val proposal = ProactiveCallTriggerEngine.evaluateOrNull(
            nowTime = LocalTime.of(23, 30),
            nowMs = 10_000_000L,
            lastProactiveCallMs = 0L,
            hasEarlyAlarmBefore7Am = true,
            minutesUntilNextMeeting = null,
            hoursSinceLastInteraction = 1,
            lastDetectedMoodLow = false
        )
        assertNotNull(proposal)
        assertEquals("Late-night check-in", proposal?.reasonTag)
    }

    @Test
    fun `respects 4-hour cooldown to avoid spamming user`() {
        val nowMs = 20_000_000L
        val oneHourAgo = nowMs - 60 * 60 * 1000L
        val proposal = ProactiveCallTriggerEngine.evaluateOrNull(
            nowTime = LocalTime.of(17, 45),
            nowMs = nowMs,
            lastProactiveCallMs = oneHourAgo,
            hasEarlyAlarmBefore7Am = true,
            minutesUntilNextMeeting = 15,
            hoursSinceLastInteraction = 6,
            lastDetectedMoodLow = true
        )
        assertNull(proposal)
    }
}
