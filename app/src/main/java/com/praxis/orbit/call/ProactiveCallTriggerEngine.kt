package com.praxis.orbit.call

import java.time.LocalTime

data class ProactiveCallProposal(
    val reasonTag: String,
    val openingWhisper: String,
    val priority: Int
)

/**
 * Phase 4: Human-first proactive call trigger engine.
 * Evaluates meaningful life moments (late-night wind-down, pre-meeting prep, quiet check-in)
 * with a strict cooldown so Orbit feels like a caring friend, never a spam notification.
 */
object ProactiveCallTriggerEngine {

    private const val MIN_COOLDOWN_MS = 4 * 60 * 60 * 1000L // 4 hours

    fun evaluateOrNull(
        nowTime: LocalTime,
        nowMs: Long,
        lastProactiveCallMs: Long,
        hasEarlyAlarmBefore7Am: Boolean,
        minutesUntilNextMeeting: Int?,
        hoursSinceLastInteraction: Int,
        lastDetectedMoodLow: Boolean
    ): ProactiveCallProposal? {
        if (lastProactiveCallMs > 0L && (nowMs - lastProactiveCallMs) < MIN_COOLDOWN_MS) {
            return null
        }

        // 1. Pre-meeting 15-min prep call
        if (minutesUntilNextMeeting != null && minutesUntilNextMeeting in 10..20) {
            return ProactiveCallProposal(
                reasonTag = "Pre-meeting check-in",
                openingWhisper = "Your meeting starts in $minutesUntilNextMeeting minutes — want a 30-second run-through?",
                priority = 1
            )
        }

        // 2. Late-night wind-down when an early alarm is set
        if (hasEarlyAlarmBefore7Am && (nowTime.hour >= 23 || nowTime.hour < 2)) {
            return ProactiveCallProposal(
                reasonTag = "Late-night check-in",
                openingWhisper = "You're still up with an early alarm tomorrow. Rough night, or just can't switch off?",
                priority = 2
            )
        }

        // 3. Quiet afternoon / low-mood check-in
        if (lastDetectedMoodLow && hoursSinceLastInteraction >= 5 && nowTime.hour in 14..21) {
            return ProactiveCallProposal(
                reasonTag = "Quick check-in",
                openingWhisper = "You've been quiet for a while — how's your head at right now?",
                priority = 3
            )
        }

        return null
    }
}
