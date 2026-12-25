package com.praxis.orbit.input

import java.util.Locale

data class RescoreDecision(
    val shouldRescore: Boolean,
    val reason: String
)

/**
 * Pure-Kotlin decision engine for Orbit's two-stage full-duplex voice loop:
 * - Cleans uppercase Zipformer streaming output for natural display & routing
 * - Computes 3-tier Smart End-of-Turn pause thresholds (550 / 850 / 1600 ms)
 * - Gates Stage-2 Whisper Base EN INT8 re-scoring using acoustic ysProbs,
 *   speech-duration mismatches, Hinglish cues, and high-stakes actions.
 */
object TwoStageEndpointPolicy {

    const val SHORT_PAUSE_MS = 550L
    const val NORMAL_PAUSE_MS = 850L
    const val PATIENT_PAUSE_MS = 1_600L
    const val MAX_UTTERANCE_MS = 22_000L
    const val RING_IDLE_CLOSE_MS = 10_000L
    const val BARGE_IN_MIN_SPEECH_MS = 220L
    const val BARGE_IN_MIN_RMS = 0.014f
    const val WHISPER_IDLE_UNLOAD_MS = 120_000L

    /** Mean log-probability below this (~exp(-0.85) ≈ 0.43 token prob) triggers Whisper rescue. */
    const val LOW_MEAN_LOG_PROB_THRESHOLD = -0.85f

    private val QUICK_COMPLETE_COMMANDS = setOf(
        "yes", "yeah", "yep", "no", "nope", "stop", "cancel", "done",
        "next", "skip", "bye", "thanks", "thank you", "ok", "okay", "sure",
        "call", "quiet", "mute", "pause", "resume"
    )

    private val CONTINUATION_TRAILING_WORDS = setOf(
        "and", "but", "so", "or", "because", "like", "uh", "um", "err",
        "around", "about", "from", "to", "with", "in", "on", "at", "for",
        "the", "a", "an", "my", "your", "that", "this", "which", "when",
        "if", "then", "maybe", "almost", "near", "somehow", "actually"
    )

    private val HINGLISH_OR_INDIAN_CUES = Regex(
        """\b(?:kal|aaj|chalo|theek|thik|nahi|nahin|haan|kya|bhai|yaar|sir|ji|tha|thi|gaya|kiya|abhi|mera|meri|mere|karo|batao|dikhao|dekh)\b""",
        RegexOption.IGNORE_CASE
    )

    private val KNOWN_CONFUSION_PATTERNS = Regex(
        """\b(?:days?\s+park|us\s+(?:back|bag)|mhz|matri|matrix\s+match|exercise\s+of\s+now|accessories\s+of\s+now|delhi\s+a\s+recent|true\s+camera|usely\s+right|went\s+attract|going\s+to\s+(?:jain|jen)|take\s+a\s+deep)\b""",
        RegexOption.IGNORE_CASE
    )

    private val HIGH_STAKES_ACTION_CUE = Regex(
        """\b(?:call|dial|remind|reminder|alarm|text|message|whatsapp|send|schedule|meeting)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Converts Zipformer's raw ALL-CAPS streaming text into clean readable casing
     * while preserving acronyms (`RC`, `ML`, `SQL`, `PDF`, `OTP`, `AI`, `AM`, `PM`).
     */
    fun cleanZipformerText(raw: String): String {
        val compact = raw
            .replace(Regex("""\s+"""), " ")
            .trim()
        if (compact.isEmpty()) return ""

        val acronyms = setOf("RC", "ML", "SQL", "PDF", "OTP", "AI", "AM", "PM", "ID", "UPI", "EMI", "TV", "PC")
        val words = compact.split(' ').map { token ->
            val stripped = token.trim('.', ',', '?', '!', ':', ';')
            val upper = stripped.uppercase(Locale.ROOT)
            when {
                upper in acronyms -> token.replace(stripped, upper)
                upper == "I" -> token.replace(stripped, "I")
                upper == "I'M" -> "I'm"
                upper == "I'LL" -> "I'll"
                upper == "I'VE" -> "I've"
                upper == "DON'T" -> "don't"
                upper == "CAN'T" -> "can't"
                upper == "WON'T" -> "won't"
                upper == "IT'S" -> "it's"
                upper == "THAT'S" -> "that's"
                upper == "WHAT'S" -> "what's"
                else -> token.lowercase(Locale.ROOT)
            }
        }
        val joined = words.joinToString(" ")
        return joined.replaceFirstChar { ch ->
            if (ch.isLowerCase()) ch.titlecase(Locale.ROOT) else ch.toString()
        }
    }

    /**
     * Computes adaptive silence duration before finalizing a spoken utterance.
     */
    fun requiredSilenceMs(partialText: String, speechDurationMs: Long): Long {
        val clean = partialText.trim().lowercase(Locale.ROOT)
            .replace(Regex("""[.,!?]+$"""), "")
            .trim()
        if (clean.isEmpty()) return NORMAL_PAUSE_MS

        if (clean in QUICK_COMPLETE_COMMANDS) return SHORT_PAUSE_MS
        val words = clean.split(Regex("""\s+""")).filter { it.isNotEmpty() }
        if (words.isEmpty()) return NORMAL_PAUSE_MS

        // "Call my ...", "open the ..." and "show me ..." still need an object.
        if (words.last() in CONTINUATION_TRAILING_WORDS || clean == "show me") {
            return PATIENT_PAUSE_MS
        }
        if (words.size == 2 && words.first() in setOf("call", "dial", "open", "show")) {
            return SHORT_PAUSE_MS
        }
        // Longer fluent statements finish cleanly without cutting off mid-thought
        return if (speechDurationMs >= 4_000L && words.size >= 8) 950L else NORMAL_PAUSE_MS
    }

    /**
     * Decides whether to run Stage-2 Whisper Base EN INT8 over the buffered utterance PCM.
     * Returns false for crisp quick commands so everyday taps stay instant (+0 ms).
     */
    fun needsWhisperRescore(
        zipformerText: String,
        speechDurationMs: Long,
        ysProbs: FloatArray? = null,
        knownHotwordTokens: Set<String> = emptySet(),
        whisperReady: Boolean = true
    ): RescoreDecision {
        if (!whisperReady) return RescoreDecision(false, "whisper_unavailable")

        val clean = zipformerText.trim()
        if (clean.isEmpty()) {
            return if (speechDurationMs >= 700L) {
                RescoreDecision(true, "empty_zipformer_with_speech")
            } else {
                RescoreDecision(false, "too_short_empty")
            }
        }

        val lower = clean.lowercase(Locale.ROOT).replace(Regex("""[.,!?]+$"""), "").trim()
        val words = lower.split(Regex("""\s+""")).filter { it.isNotEmpty() }

        // Keep trivial clear commands instant (+0 ms)
        if (lower in QUICK_COMPLETE_COMMANDS && speechDurationMs < 2_200L) {
            return RescoreDecision(false, "quick_command")
        }

        // Hybrid accuracy rule: Whisper Base EN is far stronger on Indian English & Hinglish,
        // and only adds ~0.5-1.3s on E2B, so rescue every multi-word / >= 1.5s turn automatically.
        if (words.size >= 3 || speechDurationMs >= 1_500L) {
            return RescoreDecision(true, "multi_word_indian_english")
        }

        // 1. Acoustic uncertainty from Zipformer's real token log-probs
        if (ysProbs != null && ysProbs.isNotEmpty()) {
            val finite = ysProbs.filter { it.isFinite() }
            if (finite.isNotEmpty()) {
                val meanLogProb = finite.average().toFloat()
                if (meanLogProb < LOW_MEAN_LOG_PROB_THRESHOLD) {
                    return RescoreDecision(true, "low_confidence_${"%.2f".format(Locale.US, meanLogProb)}")
                }
            }
        }

        // 2. Suspiciously short text for substantial speech duration
        if (speechDurationMs >= 1_800L && words.size <= 2) {
            return RescoreDecision(true, "short_for_duration")
        }

        // 3. Known Indian-English / Zipformer garble phrases
        if (KNOWN_CONFUSION_PATTERNS.containsMatchIn(lower)) {
            return RescoreDecision(true, "confusion_pattern")
        }

        // 4. Hinglish / code-switched utterances benefit strongly from Whisper Base EN
        if (HINGLISH_OR_INDIAN_CUES.containsMatchIn(lower)) {
            return RescoreDecision(true, "hinglish_cue")
        }

        // 5. High-stakes action mentioning a digit/time or unfamiliar name not in hotwords
        if (HIGH_STAKES_ACTION_CUE.containsMatchIn(lower)) {
            val hasDigit = lower.any { it.isDigit() }
            val hasHotword = knownHotwordTokens.isNotEmpty() &&
                words.any { it in knownHotwordTokens }
            if (hasDigit && !hasHotword && words.size >= 4) {
                return RescoreDecision(true, "high_stakes_numeric_action")
            }
        }

        return RescoreDecision(false, "clear_zipformer")
    }
}
