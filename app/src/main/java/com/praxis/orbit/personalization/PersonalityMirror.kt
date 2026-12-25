package com.praxis.orbit.personalization

/**
 * Phase 5: 15-Day Bonding Personality Mirror.
 * Silently adapts Orbit's conversational vibe across 4 continuous axes (0f..1f)
 * based on how the user actually talks and responds—never via settings forms.
 *
 * Emits a tiny (< 35 tokens) prompt directive so prefill stays sub-second.
 */
data class PersonalityVector(
    val warmthVsBluntness: Float = 0.5f, // 0 = very warm, 1 = very blunt/direct
    val playfulVsSerious: Float = 0.5f,  // 0 = playful, 1 = serious
    val gentleVsPushy: Float = 0.5f,     // 0 = gentle/grounding, 1 = pushy/accountability
    val briefVsDeep: Float = 0.25f,      // 0 = ultra-brief (1 line), 1 = deeper
    val interactionCount: Int = 0
) {
    /**
     * Faster learning rate during the first 15 days (~first 60 turns) so Orbit
     * rapidly mirrors the user, then settles into steady long-term continuity.
     */
    private fun learningRate(): Float = if (interactionCount < 60) 0.14f else 0.04f

    fun observeTurn(userMessage: String): PersonalityVector {
        val lr = learningRate()
        val lower = userMessage.lowercase()
        val wordCount = userMessage.trim().split(Regex("\\s+")).filter { it.isNotBlank() }.size

        var nextBlunt = warmthVsBluntness
        var nextPushy = gentleVsPushy
        var nextBrief = briefVsDeep

        // User asks for directness or accountability -> lean sharper & pushier
        if (lower.contains("push me") || lower.contains("be honest") || lower.contains("no fluff") || lower.contains("procrastinat")) {
            nextBlunt = (nextBlunt + lr).coerceIn(0f, 1f)
            nextPushy = (nextPushy + lr).coerceIn(0f, 1f)
        }

        // User expresses exhaustion / rough day -> lean warmer & gentler
        if (lower.contains("exhausted") || lower.contains("bad day") || lower.contains("drained") || lower.contains("overwhelmed")) {
            nextBlunt = (nextBlunt - lr).coerceIn(0f, 1f)
            nextPushy = (nextPushy - lr).coerceIn(0f, 1f)
        }

        // Mirror message brevity
        nextBrief = if (wordCount <= 8) {
            (nextBrief - lr * 0.6f).coerceIn(0f, 1f)
        } else if (wordCount >= 24) {
            (nextBrief + lr * 0.6f).coerceIn(0f, 1f)
        } else {
            nextBrief
        }

        return copy(
            warmthVsBluntness = nextBlunt,
            gentleVsPushy = nextPushy,
            briefVsDeep = nextBrief,
            interactionCount = interactionCount + 1
        )
    }

    /**
     * Compact (< 35 token) tone directive for the on-device SLM system prompt.
     */
    fun toCompactPromptDirective(): String {
        val style = when {
            warmthVsBluntness >= 0.65f -> "direct, sharp, zero-fluff"
            warmthVsBluntness <= 0.35f -> "warm, grounding, empathetic"
            else -> "warm yet candid"
        }
        val push = when {
            gentleVsPushy >= 0.65f -> "challenge excuses directly"
            gentleVsPushy <= 0.35f -> "keep pressure low"
            else -> "nudge gently when helpful"
        }
        val length = if (briefVsDeep <= 0.4f) "1-2 short sentences max" else "2-3 concise sentences"
        return "Tone: $style; $push; $length."
    }
}
