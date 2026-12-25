package com.praxis.orbit.companion

import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainDecision
import java.time.LocalDate
import java.util.Locale

data class DecisionSimulationResult(
    val topic: String,
    val criticAngle: String,
    val coachAngle: String,
    val spokenResponse: String,
    val followUpDateIso: String,
    val savedDecisionId: Long?
)

/**
 * Brain v9 Decision Simulator & Honest Devil's Advocate.
 * Detects consequential dilemmas, contrasts goal-aware Critic risks vs. reversible Coach steps,
 * captures current emotional state, and links the decision directly to `brain_entities` & `sessions`.
 */
object DecisionSimulatorEngine {

    private val dilemmaRegex = Regex(
        """\b(?:should\s+i|i'?m\s+torn\s+between|torn\s+between|can'?t\s+decide|cannot\s+decide|thinking\s+about\s+whether|conflicted\s+about|what\s+if\s+i|or\s+should\s+i)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isDecisionDilemma(userInput: String): Boolean {
        val cleaned = userInput.trim()
        if (cleaned.length < 14) return false
        return dilemmaRegex.containsMatchIn(cleaned)
    }

    suspend fun simulateAndRecord(
        userInput: String,
        activeGoals: List<String> = emptyList(),
        brainDao: BrainDao? = null,
        linkedEntityId: String? = null,
        sessionId: String? = null,
        today: LocalDate = LocalDate.now(),
        nowEpochMs: Long = System.currentTimeMillis()
    ): DecisionSimulationResult {
        val topic = extractTopic(userInput)
        val mood = MoodDetector.detect(userInput)
        val goalConflictHint = activeGoals.firstOrNull()?.let { goal ->
            "Check if this pulls energy away from your active goal: $goal."
        } ?: "Watch out for short-term comfort trading away next week's momentum."

        val critic = "Honest challenge: $goalConflictHint Ask yourself whether you'd regret this choice seven days from now."
        val coach = "Practical move: Treat it as a reversible test if you can—pick the smallest 24-hour step before locking in permanently."
        val followUpDate = today.plusDays(7).toString()

        val savedId = brainDao?.insertDecision(
            BrainDecision(
                entityId = linkedEntityId,
                sourceSessionId = sessionId,
                topic = topic,
                optionsSummary = userInput.trim().take(240),
                criticAngle = critic,
                coachAngle = coach,
                emotionalState = mood.name,
                chosenOption = null,
                followUpDateIso = followUpDate,
                outcomeReflection = "",
                status = "OPEN",
                createdAt = nowEpochMs,
                updatedAt = nowEpochMs
            )
        )

        val spoken = "Let's think through $topic honestly. $critic On the flip side, $coach Which side feels heavier to you right now?"
        return DecisionSimulationResult(
            topic = topic,
            criticAngle = critic,
            coachAngle = coach,
            spokenResponse = spoken,
            followUpDateIso = followUpDate,
            savedDecisionId = savedId
        )
    }

    private fun extractTopic(raw: String): String {
        val cleaned = raw.trim()
            .replace(Regex("""^(?:hey\s+orbit,?\s*|orbit,?\s*|honestly,?\s*)""", RegexOption.IGNORE_CASE), "")
            .replace(Regex("""^(?:should\s+i|i'?m\s+torn\s+between|i\s+can'?t\s+decide\s+(?:if|whether)|thinking\s+about\s+whether)\s+""", RegexOption.IGNORE_CASE), "")
            .trimEnd('?', '.', '!')
            .trim()
        return if (cleaned.length >= 4) {
            cleaned.take(64).replaceFirstChar { it.lowercase(Locale.ROOT) }
        } else {
            "this choice"
        }
    }
}
