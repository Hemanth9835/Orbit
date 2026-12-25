package com.praxis.orbit.companion

import java.util.Locale

enum class UserMood(
    val ttsSpeechRate: Float,
    val ttsPitch: Float,
    val companionToneHint: String
) {
    STRESSED(
        ttsSpeechRate = 0.92f,
        ttsPitch = 0.96f,
        companionToneHint = "User feels stressed or overwhelmed. Slow down, validate how heavy things feel first, and offer ONE tiny calming next step."
    ),
    TIRED(
        ttsSpeechRate = 0.90f,
        ttsPitch = 0.94f,
        companionToneHint = "User is exhausted or drained. Be gentle, warm, and protective of their rest—don't overload them with tasks."
    ),
    LOW(
        ttsSpeechRate = 0.90f,
        ttsPitch = 0.93f,
        companionToneHint = "User sounds down or discouraged. Listen like a close friend, acknowledge their feelings warmly, and avoid toxic positivity."
    ),
    EXCITED(
        ttsSpeechRate = 1.06f,
        ttsPitch = 1.05f,
        companionToneHint = "User is excited or proud! Match their energy warmly, celebrate the win, and ask a curious follow-up."
    ),
    GRATEFUL(
        ttsSpeechRate = 0.98f,
        ttsPitch = 1.02f,
        companionToneHint = "User feels appreciative or upbeat. Respond warmly and keep the momentum natural."
    ),
    CALM(
        ttsSpeechRate = 0.98f,
        ttsPitch = 1.00f,
        companionToneHint = "User is steady and focused. Be clear, friendly, and gently proactive."
    ),
    NEUTRAL(
        ttsSpeechRate = 1.00f,
        ttsPitch = 1.00f,
        companionToneHint = "Speak like a warm, real friend—natural, concise, emotionally present, and curious."
    )
}

/**
 * Lightweight <1 ms on-device emotional tone detector supporting English + Hinglish cues.
 * Modulates Android built-in Neural TTS prosody and SLM companion guidance with zero RAM overhead.
 */
object MoodDetector {

    private val stressedRegex = Regex(
        """\b(?:stressed|overwhelmed|anxious|panic|worried|pressure|deadline|too\s+much|tension|freaking\s+out|behind|stuck)\b""",
        RegexOption.IGNORE_CASE
    )
    private val tiredRegex = Regex(
        """\b(?:tired|exhausted|drained|sleepy|burnt\s*out|burnout|thak\s+gaya|thak\s+gayi|no\s+energy|long\s+day|heavy\s+day)\b""",
        RegexOption.IGNORE_CASE
    )
    private val lowRegex = Regex(
        """\b(?:sad|lonely|down|depressed|frustrated|angry|annoyed|upset|failed|guilty|bad\s+day|procrastinat|skipped\s+again|disappointed)\b""",
        RegexOption.IGNORE_CASE
    )
    private val excitedRegex = Regex(
        """\b(?:excited|awesome|amazing|crushed\s+it|nailed\s+it|got\s+the|promoted|passed|happy|great\s+day|super\s+pumped|maza\s+aa\s+gaya|win|won)\b""",
        RegexOption.IGNORE_CASE
    )
    private val gratefulRegex = Regex(
        """\b(?:thank\s+you|thanks|grateful|appreciate|relieved|feeling\s+better|good\s+now)\b""",
        RegexOption.IGNORE_CASE
    )
    private val calmRegex = Regex(
        """\b(?:good|fine|okay|chill|focused|productive|peaceful|sorted|all\s+good)\b""",
        RegexOption.IGNORE_CASE
    )

    fun detect(text: String): UserMood {
        val cleaned = text.trim().lowercase(Locale.ROOT)
        if (cleaned.isBlank()) return UserMood.NEUTRAL
        return when {
            stressedRegex.containsMatchIn(cleaned) -> UserMood.STRESSED
            tiredRegex.containsMatchIn(cleaned) -> UserMood.TIRED
            lowRegex.containsMatchIn(cleaned) -> UserMood.LOW
            excitedRegex.containsMatchIn(cleaned) -> UserMood.EXCITED
            gratefulRegex.containsMatchIn(cleaned) -> UserMood.GRATEFUL
            calmRegex.containsMatchIn(cleaned) -> UserMood.CALM
            else -> UserMood.NEUTRAL
        }
    }
}
