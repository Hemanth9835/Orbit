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
        """(?i)[\[(]\s*(?:[^()\[\]]{0,45}\s+)?(?:noise|static|sound|music|silence|buzzing|humming|clicking|beeping|ringing|rustling|tapping|knocking|clapping|applause|coughing|breathing(?:\s+(?:deeply|heavily|loudly|softly|hard|slowly|rapidly))?|inaudible|blank_audio|whirring|hissing|wind|laughter|sighs?)(?:\s+(?:sound|noise|continues|in the background))?\s*[\])]"""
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

// Direct transcript trials only. Preserve the original PCM for an independent preprocessing pass.
internal object DirectSpeech {
    fun prepare(pcm: FloatArray, quietBlocks: Int): FloatArray {
        // Keep 864 ms for Whisper without shortening the live pause allowance.
        val end = (pcm.size - (quietBlocks - 9).coerceAtLeast(0) * 1536).coerceIn(1, pcm.size)
        val out = FloatArray(end)
        // One-pole 70 Hz high-pass at 16 kHz. Suppress DC and handling rumble before gain.
        var prev = pcm[0]
        var y = 0f
        var peak = 0f
        for (i in out.indices) {
            y = 0.973f * (y + pcm[i] - prev)
            prev = pcm[i]
            out[i] = y
            peak = maxOf(peak, kotlin.math.abs(y))
        }
        val gain = if (peak < 0.0006f) 1f else (0.45f / peak).coerceIn(1f, 12f)
        for (i in out.indices) out[i] = (out[i] * gain).coerceIn(-0.98f, 0.98f)
        return out
    }

    fun fragment(text: String, hits: Int): Boolean =
        hits <= 10 && text.lowercase().trim().trimEnd('.', ',', '?', '!') in
            setOf("the", "a", "an", "uh", "um", "and")

    private val digits = "zero one two three four five six seven eight nine".split(" ")
    private val tokens = Regex("""[0-9]+|[a-z]+(?:'[a-z]+)?""")
    private val otherNumbers = Regex("""ten|eleven|twelve|thirteen|fourteen|fifteen|sixteen|seventeen|eighteen|nineteen|twenty|thirty|forty|fifty|sixty|seventy|eighty|ninety|hundred|thousand""")
    private val polarity = setOf("not", "no", "never", "except", "without", "instead", "sorry")
    fun sensitive(text: String): String = buildString {
        for (match in tokens.findAll(text.lowercase().replace('\u2019', '\''))) {
            val word = match.value
            when {
                word.first().isDigit() -> append(word)
                word in digits -> append(digits.indexOf(word))
                word.matches(otherNumbers) -> append("|$word|")
                word.endsWith("n't") -> append("|not|")
                word in polarity -> append("|$word|")
                word == "am" || word == "pm" -> if (isNotEmpty()) append("|$word|")
            }
        }
    }
}


/** Rerank whole Whisper hypotheses only in isolated direct mode. No contact access. */
internal object DirectReview {
    private val names = """
        aarav aarohi aditi aditya akash akshay amit amrita ananya anjali ankit anu arjun
        arun asha ashwin ayush bhavna chitra deepa deepak dev dhruv diya divya farhan
        ganesh gauri harish hema imran ishaan isha jaya kabir karan kavya kiran krishna
        lakshmi madhav manish mira meera mihir mohan neha nikhil nisha nitin pallavi pooja
        pradeep pranav priya rahul raj rajesh rakesh ravi rishabh rohan rohit sai
        sakshi sameer sanjay sara shreya sneha srinivas sunil swati tanvi tarun
        vaishnavi varun vijay vikram vinay vishal vivek yash zoya
    """.trim().split(Regex("""\s+""")).toSet()
    private val words = Regex("[a-z]+")
    private val context = Regex("""\b(?:met|meet|saw|with|introduced|called|ran|spoke|introduced|works with|invited|thanked|helped|texted|emailed|classmate|manager|from|shared|joined|and|asked|told|sent|visited|friend|cousin|sister|brother|colleague|named)\b""")
    private val numericSlot = Regex("""\b(?:platform|gate|room|table|bus|seat|flight|train|flat|route|order|token|number|code|pin|extension)\b""")
    private val ambiguous = Regex("""\b(?:platform|gate|room|table|bus|seat|flight|train|flat|route|order|token|number|code|pin|extension)(?: number)?(?: is| was)? (?:for|to|too|won|ate|oh)(?=\s*(?:[,.!?]|$|\b(?:actually|sorry|not|instead)\b))""")
    private val missing = Regex("""\b(?:number|code|pin|extension) (?:is|was)\s*[.!?]*$""")
    private val clipped = Regex("""^(?:go|oh|uh|a|the|to|for)\s+(\d+|zero|one|two|three|four|five|six|seven|eight|nine)[.!?]*$""")
    private val brokenDigits = Regex("""\b\d(?:,\s*\d){2,}\b""")
    private val decimal = Regex("""\d[.:]\d""")
    private val correction = Regex("""\b(?:actually|rather|i meant|correction)\b""")
    private fun tokens(s: String) = words.findAll(s.lowercase()).map { it.value }.toList()
    private fun key(s: String): String {
        val text = s.lowercase()
        return DirectSpeech.sensitive(text) + correction.findAll(text).joinToString { it.value } +
            decimal.findAll(text).joinToString { it.value }
    }

    fun review(s: String): Boolean = s.isNotBlank() &&
        (key(s).isNotEmpty() || numericSlot.containsMatchIn(s.lowercase()) ||
            context.containsMatchIn(s.lowercase()) || tokens(s).any { it in names })

    data class Result(val text: String?, val reason: String)
    fun choose(first: String, second: String) = compare(first, second).text

    // Resample only a bounded direct-test clip. This changes speed and pitch together.
    fun slower(pcm: FloatArray): FloatArray {
        if (pcm.isEmpty()) return pcm
        return FloatArray(((pcm.size - 1) / 0.92).toInt() + 1) { i ->
            val x = i * 0.92
            val k = x.toInt()
            pcm[k] + (pcm[minOf(k + 1, pcm.lastIndex)] - pcm[k]) * (x - k).toFloat()
        }
    }

    fun retryName(text: String): Boolean {
        val lower = text.lowercase()
        return key(lower).isEmpty() && context.containsMatchIn(lower) &&
            !numericSlot.containsMatchIn(lower) && tokens(lower).count { it in names } < 2
    }

    private val articles = setOf("the", "a", "an")
    private val protected = setOf("i","we","he","she","they","you","not","it","me","him","her","them","us","my","our","your")
    private val verbs = setOf("shared","joined","told","sent","called","asked","visited","met","helped")
    private fun sound(s: String) = s.replace("sh","s").replace("ph","f").replace("th","t")
        .replace("v","w").replace("ee","i").replace("aa","a").replace(Regex("""(.)\1+"""), "$1")

    fun compare(first: String, second: String): Result {
        fun keep(reason: String) = Result(first, reason)
        val a = first.lowercase().trim()
        val b = second.lowercase().trim()
        if (listOf(a,b).any { ambiguous.containsMatchIn(it) || missing.containsMatchIn(it) ||
                clipped.matches(it) || brokenDigits.containsMatchIn(it) }) return Result(null,"suspect_number")
        val signature = key(a)
        if (signature != key(b)) return Result(null,"value_conflict")
        if (signature.isNotEmpty()) {
            if (numericSlot.containsMatchIn(a) != numericSlot.containsMatchIn(b)) return Result(null,"slot_conflict")
            return keep("value_agreement")
        }
        val x = tokens(a)
        val y = tokens(b)
        if (x == y) return keep("same_words")
        if (!context.containsMatchIn(b)) return keep("no_context")
        val prefix = x.zip(y).takeWhile { it.first == it.second }.size
        val suffix = x.drop(prefix).reversed().zip(y.drop(prefix).reversed())
            .takeWhile { it.first == it.second }.size
        val old = x.drop(prefix).dropLast(suffix)
        val replacement = y.drop(prefix).dropLast(suffix)
        val candidate = replacement.singleOrNull()
        if (candidate == null || candidate !in names) return keep("no_single_name")
        val strongSlot = y.getOrNull(prefix-1) in setOf("friend","cousin","named","met","with","into","called","colleague","and") ||
            y.getOrNull(prefix+1) in verbs
        if (prefix + suffix < (if (strongSlot) 2 else 3) || old.size > 3) return keep("weak_context")
        if (old.isEmpty()) return if (prefix == 0 && x.firstOrNull() in verbs && suffix >= 3)
            Result(second,"restore_subject") else keep("insertion")
        if (old.any { it in protected || it in names }) return keep("protected_word")
        val previous = old.dropWhile { it in articles }.joinToString("")
        if (previous.isEmpty()) return keep("empty_span")
        if (previous.filterNot { it in "aeiou" } == candidate.filterNot { it in "aeiou" }) return keep("spelling")
        val left = sound(previous)
        val right = sound(candidate)
        val shared = left.toSet().intersect(right.toSet()).size
        val near = left == right || (left.first() == right.first() && shared >= 3 &&
            kotlin.math.abs(left.length - right.length) <= 3)
        return if (near && (old.size <= 2 || strongSlot)) Result(second,"name_match") else keep("weak_sound")
    }
}
