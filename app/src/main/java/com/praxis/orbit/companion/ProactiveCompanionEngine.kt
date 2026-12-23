package com.praxis.orbit.companion

import com.praxis.orbit.data.brain.BrainCommitment
import com.praxis.orbit.data.brain.BrainDecision
import com.praxis.orbit.data.brain.BrainSession
import org.json.JSONArray

enum class CallTriggerReason {
    MANUAL_USER_CALL,
    MORNING_CHECK_IN,
    NIGHT_REFLECTION,
    POSTPONEMENT_CHECK_IN,
    DECISION_FOLLOW_UP,
    REMINDER_CALL
}

data class ProactiveCallOpener(
    val reason: CallTriggerReason,
    val callerSubtitle: String,
    val spokenGreeting: String
)

/**
 * Generates emotionally aware, human-like opening lines when Orbit calls the user.
 * Reads Brain v9 unified `BrainSession` (with `endMood` emotional continuity),
 * `BrainCommitment` postponements, and `BrainDecision` follow-ups.
 */
object ProactiveCompanionEngine {

    fun isWithinQuietHours(hourOfDay: Int, quietStart: Int = 23, quietEnd: Int = 7): Boolean {
        val h = hourOfDay.coerceIn(0, 23)
        return if (quietStart > quietEnd) {
            h >= quietStart || h < quietEnd
        } else {
            h in quietStart until quietEnd
        }
    }

    fun buildCallOpener(
        userName: String,
        hourOfDay: Int,
        reason: CallTriggerReason,
        lastSession: BrainSession? = null,
        topPostponement: BrainCommitment? = null,
        dueDecision: BrainDecision? = null,
        reminderTitle: String? = null,
        reminderTimeLabel: String? = null,
        contactName: String? = null,
        contactNumber: String? = null,
        urgentSummary: String? = null,
        expiringDocSummary: String? = null
    ): ProactiveCallOpener {
        val name = userName.trim().ifBlank { "Friend" }

        if (reason == CallTriggerReason.REMINDER_CALL && !reminderTitle.isNullOrBlank()) {
            val timeBit = reminderTimeLabel?.takeIf { it.isNotBlank() }?.let { " at $it" }.orEmpty()
            val contactBit = contactName?.takeIf { it.isNotBlank() && !reminderTitle.contains(it, ignoreCase = true) }
                ?.let { " with $it" }.orEmpty()
            return ProactiveCallOpener(
                reason = reason,
                callerSubtitle = "Reminder • $reminderTitle",
                spokenGreeting = "Hey $name! Quick reminder call — it's time for $reminderTitle$contactBit$timeBit. Ready to jump on it, or should I check back in later?"
            )
        }
        val timeGreeting = when {
            hourOfDay in 5..11 -> "Good morning"
            hourOfDay in 12..16 -> "Hey"
            hourOfDay in 17..20 -> "Good evening"
            else -> "Hey"
        }
        val openThread = lastSession?.openThreadsJson?.let { firstThread(it) }

        // 1. Decision Follow-up Check-in
        if (reason == CallTriggerReason.DECISION_FOLLOW_UP && dueDecision != null) {
            return ProactiveCallOpener(
                reason = reason,
                callerSubtitle = "Checking in on your decision",
                spokenGreeting = "Hi $name, how are you? I wanted to check back in on ${dueDecision.topic}. How is that feeling now?"
            )
        }

        // 2. Postponement Nudge Call (warm best-friend accountability)
        if (reason == CallTriggerReason.POSTPONEMENT_CHECK_IN && topPostponement != null && topPostponement.postponeCount >= 2) {
            return ProactiveCallOpener(
                reason = reason,
                callerSubtitle = "Checking in on ${topPostponement.title}",
                spokenGreeting = "Hi $name, how's your day going? Quick friend check-in — you've pushed ${topPostponement.title} ${topPostponement.postponeCount} times now. Want to knock out a tiny five-minute piece today, or drop it guilt-free?"
            )
        }

        // 3. Morning Check-in with Emotional Continuity from Last Night
        if (reason == CallTriggerReason.MORNING_CHECK_IN) {
            val endedHeavy = lastSession?.endMood == UserMood.STRESSED.name ||
                lastSession?.endMood == UserMood.LOW.name ||
                lastSession?.endMood == UserMood.TIRED.name
            val radarNote = listOfNotNull(
                urgentSummary?.takeIf { it.isNotBlank() },
                expiringDocSummary?.takeIf { it.isNotBlank() }
            ).joinToString(" Also, ")
            val spoken = when {
                endedHeavy && !openThread.isNullOrBlank() ->
                    "$timeGreeting $name. Last time sounded a bit heavy around $openThread — did you get some rest? How's your head feeling this morning?"
                radarNote.isNotBlank() ->
                    "$timeGreeting $name! Quick heads up: $radarNote. Want to tackle that first?"
                !openThread.isNullOrBlank() ->
                    "$timeGreeting $name! How are you feeling today? Last time we talked about $openThread — how are you feeling about it this morning?"
                topPostponement != null && topPostponement.postponeCount >= 2 ->
                    "$timeGreeting $name! How's your morning starting out? Just a gentle nudge — ${topPostponement.title} has been sitting on your list. What's the one thing you really want to win today?"
                else ->
                    "$timeGreeting $name! How are you? How's your morning starting out?"
            }
            return ProactiveCallOpener(
                reason = reason,
                callerSubtitle = "Morning Check-In",
                spokenGreeting = spoken
            )
        }

        // 4. Night Reflection Call
        if (reason == CallTriggerReason.NIGHT_REFLECTION) {
            val spoken = if (lastSession?.endMood == UserMood.STRESSED.name || lastSession?.endMood == UserMood.TIRED.name) {
                "Hey $name, how did the rest of your day turn out? Earlier sounded heavy — want to unpack it for a minute before you wind down?"
            } else {
                "Hey $name, how are you? How did your day go today? Anything still sitting on your mind?"
            }
            return ProactiveCallOpener(
                reason = reason,
                callerSubtitle = "Evening Wind-Down",
                spokenGreeting = spoken
            )
        }

        // 5. Default Manual / Spontaneous Call
        val spoken = if (!openThread.isNullOrBlank()) {
            "Hi $name, how are you? How's your day going? By the way, last time you mentioned $openThread — any update on that?"
        } else {
            "Hi $name, how are you? How's your day going?"
        }
        return ProactiveCallOpener(
            reason = reason,
            callerSubtitle = "Orbit • Personal Companion",
            spokenGreeting = spoken
        )
    }

    private fun firstThread(rawJson: String): String? {
        return runCatching {
            val arr = JSONArray(rawJson)
            (0 until arr.length()).asSequence()
                .map { arr.optString(it).trim() }
                .firstOrNull { it.isNotBlank() }
        }.getOrNull()
    }
}
