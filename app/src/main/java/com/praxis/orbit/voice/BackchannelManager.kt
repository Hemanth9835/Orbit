package com.praxis.orbit.voice

import java.util.Locale

enum class EmotionCategory {
    POSITIVE_EMOTIONAL,
    NEGATIVE_EMOTIONAL,
    NEUTRAL,
    UNCERTAIN,
    THINKING,
    CONTINUATION,
    DIRECT_REQUEST
}

data class ClassificationResult(
    val category: EmotionCategory,
    val confidence: Float
)

sealed interface BackchannelDecision {
    object Silence : BackchannelDecision
    data class Acknowledge(
        val text: String,
        val category: EmotionCategory
    ) : BackchannelDecision
}

/**
 * Intelligent Backchanneling Manager.
 * Evaluates voice pauses, transcript rules, and classification confidence to decide
 * whether Orbit should emit a short acknowledgement or remain silent.
 *
 * Privacy Guarantee: Emotional classifications are ephemeral and NEVER stored as permanent memories.
 */
class BackchannelManager(
    var minPauseMsForEval: Long = 1800L,
    var maxPauseMsForAck: Long = 3500L,
    var cooldownMs: Long = 10000L
) {

    private var lastBackchannelTimeMs: Long = 0L

    fun classifyDeterministic(userInput: String): ClassificationResult {
        val lower = userInput.trim().lowercase(Locale.ROOT)
        if (lower.isBlank()) return ClassificationResult(EmotionCategory.UNCERTAIN, 0f)

        // Continuation cues
        val continuationEndings = listOf(" and", " because", " so", " or", " but", " then", " also", " like", " um", " uh")
        if (continuationEndings.any { lower.endsWith(it) } || lower.endsWith(",")) {
            return ClassificationResult(EmotionCategory.CONTINUATION, 0.95f)
        }

        // Direct action requests
        val actionKeywords = listOf("alarm", "remind", "reminder", "schedule", "meeting", "calendar", "call", "add task", "set ", "create ", "delete ", "edit ")
        if (actionKeywords.any { lower.contains(it) }) {
            return ClassificationResult(EmotionCategory.DIRECT_REQUEST, 0.95f)
        }

        // Positive emotion cues
        val positiveCues = listOf("i passed", "i won", "got the job", "promoted", "great news", "finally finished", "so happy", "awesome", "celebrate")
        if (positiveCues.any { lower.contains(it) }) {
            return ClassificationResult(EmotionCategory.POSITIVE_EMOTIONAL, 0.9f)
        }

        // Negative emotion cues
        val negativeCues = listOf("feeling down", "terrible day", "failed my", "sad about", "lost my", "drained", "exhausted", "really stressed", "upset")
        if (negativeCues.any { lower.contains(it) }) {
            return ClassificationResult(EmotionCategory.NEGATIVE_EMOTIONAL, 0.9f)
        }

        return ClassificationResult(EmotionCategory.NEUTRAL, 0.6f)
    }

    fun evaluatePause(
        transcript: String,
        pauseDurationMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): BackchannelDecision {
        // Timing thresholds: 0-1800ms -> silence; 1800-3500ms -> evaluate; > 3500ms -> consider end-of-turn
        if (pauseDurationMs < minPauseMsForEval || pauseDurationMs > maxPauseMsForAck) {
            return BackchannelDecision.Silence
        }

        // Cooldown safeguard
        if (nowMs - lastBackchannelTimeMs < cooldownMs) {
            return BackchannelDecision.Silence
        }

        val classification = classifyDeterministic(transcript)
        if (classification.confidence < 0.75f) {
            return BackchannelDecision.Silence
        }

        val decision = when (classification.category) {
            EmotionCategory.POSITIVE_EMOTIONAL -> {
                BackchannelDecision.Acknowledge("That's awesome!", EmotionCategory.POSITIVE_EMOTIONAL)
            }
            EmotionCategory.NEGATIVE_EMOTIONAL -> {
                BackchannelDecision.Acknowledge("I hear you. Take your time.", EmotionCategory.NEGATIVE_EMOTIONAL)
            }
            EmotionCategory.CONTINUATION,
            EmotionCategory.DIRECT_REQUEST,
            EmotionCategory.THINKING,
            EmotionCategory.UNCERTAIN,
            EmotionCategory.NEUTRAL -> BackchannelDecision.Silence
        }

        if (decision is BackchannelDecision.Acknowledge) {
            lastBackchannelTimeMs = nowMs
        }

        return decision
    }

    fun resetCooldown() {
        lastBackchannelTimeMs = 0L
    }
}
