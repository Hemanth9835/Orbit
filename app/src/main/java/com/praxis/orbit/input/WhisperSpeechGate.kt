package com.praxis.orbit.input

/** Per-turn decisions for 96 ms PCM blocks. All levels are measured before gain. */
internal class WhisperSpeechGate(private val guardedCall: Boolean = false) {
    var noise = 0.0005f
        private set
    var started = false
        private set
    var onset = "none"
        private set
    var activeBlocks = 0
        private set
    var quietBlocks = 0
        private set
    private var run = 0
    private var low = 0f
    private var high = 0f
    private var resumed = false
    private var confirmedBlocks = 0
    private val neuralSeen get() = confirmedBlocks > 0

    // Limit amplification of background noise and leave peak headroom.
    fun gain(peak: Float): Float = minOf(6f, 0.006f / noise, 0.85f / peak.coerceAtLeast(0.001f))
        .coerceAtLeast(1f)

    fun observe(rms: Float, neural: Boolean?) {
        val loud = rms >= maxOf(0.0015f, noise * 3.5f)
        if (loud) {
            low = if (run == 0) rms else minOf(low, rms)
            high = if (run == 0) rms else maxOf(high, rms)
            run++
        } else {
            run = 0
        }
        // A working Silero detector must confirm speech. The rolling PCM buffer
        // retains the leading syllable while confirmation is pending.
        if (neural == true) {
            if (quietBlocks >= 4 && confirmedBlocks > 0) resumed = true
            confirmedBlocks++
        }
        val active = neural ?: (run >= 2 && (run < 6 || high >= low * 1.35f))
        if (active) {
            if (!started) onset = if (neural == true) "silero" else "energy"
            started = true
            activeBlocks++
            quietBlocks = 0
        } else if (started) {
            quietBlocks++
        } else if (!loud || run >= 6) {
            noise = (noise * 0.8f + rms * 0.2f).coerceIn(0.00035f, 0.012f)
        }
    }

    // Restore the old nine-block decoder tail without keeping the microphone open.
    fun decoderPaddingSamples(sampleRate: Int): Int =
        if (finished && neuralSeen) (9 - quietBlocks).coerceAtLeast(0) * 96 * sampleRate / 1000 else 0

    val finished: Boolean
        get() = started && quietBlocks >= when {
            // Allow repeated breaths plus Silero reactivation delay in guarded calls.
            guardedCall -> 18
            // Preserve an internal breath even after a long first clause. Once
            // speech resumes we can finish faster, with a guard for a second pause.
            neuralSeen && resumed && confirmedBlocks >= 21 -> 7
            neuralSeen && confirmedBlocks < 21 -> 18
            neuralSeen -> 13
            else -> 12
        }
}

// Remove acoustic annotations, preserving spoken words next to a sound label.
internal object WhisperNoiseLabels {
    private val annotation = Regex(
        """(?i)[\[(]\s*(?:[^()\[\]]{0,45}\s+)?(?:noise|static|sound|music|silence|buzzing|humming|clicking|beeping|ringing|rustling|tapping|knocking|clapping|applause|coughing|breathing|inaudible|blank_audio|whirring|hissing|wind|laughter|sighs?)(?:\s+(?:sound|noise|continues|in the background))?\s*[\])]"""
    )
    private val sound = Regex(
        """(?i)(?:\[[^\[\]\n]{1,96}]|\*[^*\n]{1,96}\*|\((?:sound of |sounds of |background |distant |inaudible|mumbling|murmuring|clears? throat|throat clearing|cough|sneez|sizzl|clatter|clang|chop|footsteps|door |water |kitchen |utensil|dishes |pan |pots |loud |indistinct |speaking |people |unintelligible)[^()\n]{0,70}\))"""
    )
    fun strip(text: String): String = annotation.replace(sound.replace(text, " "), " ")
        .replace(Regex("""\s+"""), " ").trim()
}

internal object VoiceMatch {
    // Experimental threshold. Never use a single voice sample as authentication.
    const val MIN_SCORE = 0.45
    fun score(a: FloatArray, b: FloatArray): Double {
        if (a.isEmpty() || a.size != b.size) return -1.0
        var dot = 0.0
        var aa = 0.0
        var bb = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            aa += a[i] * a[i]
            bb += b[i] * b[i]
        }
        val denom = kotlin.math.sqrt(aa * bb)
        return if (denom > 0 && denom.isFinite() && dot.isFinite()) dot / denom else -1.0
    }

    fun enrollment(text: String) = text.lowercase().replace(Regex("[^a-z ]"), "").trim()
        .removePrefix("please ") == "learn my voice for this call"
}
