package com.praxis.orbit.voice

import com.praxis.orbit.intelligence.ChronosTemporalParser

/**
 * Offline voice transcript normalizer & N-best beam reranker:
 * 1. Scores Android SpeechRecognizer N-best beams against Orbit's real domain vocabulary
 *    so correct alternatives (e.g. "15 to 20 days back") beat corrupted beam #1 ("15 to 20 days Park").
 * 2. Applies safe, context-gated Indian-English / Hinglish ASR repairs without corrupting valid prose.
 */
object VoiceTranscriptNormalizer {

    private val pastTenseHindiCueRegex = Regex(
        """\b(?:tha|thi|the|gaya|gayi|kiya|kiye|diya|liya|mila|hua|maine|yesterday)\b""",
        RegexOption.IGNORE_CASE
    )

    private val mediaContextRegex = Regex(
        """\b(?:gallery|photos?|photographs?|images?|pictures?|pics?|camera|vault|screenshot|trip|went\s+to|manali|mcleodganj|dharamshala|whiteboard|marker|pdf|docs?|documents?)\b""",
        RegexOption.IGNORE_CASE
    )

    private val techContextRegex = Regex(
        """\b(?:deep\s+learning|python|sql|interview|prep|roles?|jobs?|engineer|database|query|transformer|architecture)\b""",
        RegexOption.IGNORE_CASE
    )

    private val workContextRegex = Regex(
        """\b(?:notes?|task|quick|work|capture|read|listen|phone|remind|reminder|update)\b""",
        RegexOption.IGNORE_CASE
    )

    // Positive collocation/domain priors for N-best beam selection
    private val beamRewards: List<Pair<Regex, Double>> = listOf(
        Regex("""\b(?:days?|weeks?|months?|years?)\s+(?:back|ago)\b""", RegexOption.IGNORE_CASE) to 2.2,
        Regex("""\b\d+\s+to\s+\d+\s+(?:images?|photos?|photographs?|pics?)\b""", RegexOption.IGNORE_CASE) to 1.8,
        Regex("""\busually\s+write\b""", RegexOption.IGNORE_CASE) to 1.6,
        Regex("""\b(?:chalo\s+)?(?:take\s+care|theek\s+hai)\b""", RegexOption.IGNORE_CASE) to 1.5,
        Regex("""\bgive\s+me\s+the\s+(?:photos?|images?|pictures?)\b""", RegexOption.IGNORE_CASE) to 1.4,
        Regex("""\bclicked\s+those\s+(?:photos?|images?)\b""", RegexOption.IGNORE_CASE) to 1.3,
        Regex("""\bfind\s+for\s+me\b""", RegexOption.IGNORE_CASE) to 1.1,
        Regex("""\bwent\s+(?:up|to)\b""", RegexOption.IGNORE_CASE) to 1.0,
        Regex("""\bthrough\s+(?:my\s+)?camera\b""", RegexOption.IGNORE_CASE) to 1.0,
        Regex("""\b(?:in|from)\s+the\s+(?:gallery|vault)\b""", RegexOption.IGNORE_CASE) to 0.9,
        Regex("""\b(?:whiteboard|marker|transformer|architecture|screenshot|insurance|permission|access|reminder|schedule|notification)\b""", RegexOption.IGNORE_CASE) to 0.6
    )

    // Strong negative priors for real Indian-English ASR corruptions seen in device logs
    private val beamPenalties: List<Pair<Regex, Double>> = listOf(
        Regex("""\bdays?\s+park\b""", RegexOption.IGNORE_CASE) to -3.2,
        Regex("""\b\d+(?:\.\d+)?\s+us\s+(?:back|bag)\b""", RegexOption.IGNORE_CASE) to -3.0,
        Regex("""\b\d+\s+to\s+\d+\s+mhz\b""", RegexOption.IGNORE_CASE) to -2.6,
        Regex("""\busely\s+right\b""", RegexOption.IGNORE_CASE) to -2.2,
        Regex("""\bwent\s+attract\b""", RegexOption.IGNORE_CASE) to -2.2,
        Regex("""\b(?:exercise|accessories)\s+of\s+now\b""", RegexOption.IGNORE_CASE) to -2.0,
        Regex("""\btrue\s+camera\b""", RegexOption.IGNORE_CASE) to -1.6,
        Regex("""\b10\s+(?:matri|matrix)\s+match(?:es)?\b""", RegexOption.IGNORE_CASE) to -1.6,
        Regex("""\btake\s+a\s+deep\b""", RegexOption.IGNORE_CASE) to -1.5,
        Regex("""\bget\s+a\s+bank\b""", RegexOption.IGNORE_CASE) to -1.5,
        Regex("""\bfine\s+for\s+me\b""", RegexOption.IGNORE_CASE) to -1.2,
        Regex("""\bgive\s+me\s+a\s+the\b""", RegexOption.IGNORE_CASE) to -1.0,
        Regex("""\bgive\s+me\s+a\s+(?:photos?|images?)\b""", RegexOption.IGNORE_CASE) to -1.0
    )

    private fun stripTrailingSlashes(raw: String): String =
        raw.replace(Regex("""[\\/]+(?=\s|$)"""), "").trim()

    /**
     * Picks the cleanest, most intent-coherent hypothesis from Android SpeechRecognizer N-best beams.
     */
    fun selectBestBeam(beams: List<String>, hasVisualMatchesContext: Boolean = false): String {
        val cleaned = beams
            .map { stripTrailingSlashes(it) }
            .filter { it.isNotEmpty() }
            .distinct()
        if (cleaned.isEmpty()) return ""
        if (cleaned.size == 1) return cleaned.first()

        var bestText = cleaned.first()
        var bestScore = Double.NEGATIVE_INFINITY
        cleaned.forEachIndexed { idx, candidate ->
            // Mild rank prior so beam #1 wins ties cleanly
            var score = (cleaned.size - idx) * 0.15
            for ((regex, reward) in beamRewards) {
                if (regex.containsMatchIn(candidate)) score += reward
            }
            for ((regex, penalty) in beamPenalties) {
                if (regex.containsMatchIn(candidate)) score += penalty
            }
            if (hasVisualMatchesContext &&
                Regex("""\b(?:none|not|wrong|these|those|match|matches|different)\b""", RegexOption.IGNORE_CASE)
                    .containsMatchIn(candidate)
            ) {
                score += 0.7
            }
            if (score > bestScore) {
                bestScore = score
                bestText = candidate
            }
        }
        return bestText
    }

    /**
     * Reranks N-best ASR beams and normalizes the winning transcript on the fly.
     */
    fun normalizeFromBeams(beams: List<String>, hasVisualMatchesContext: Boolean = false): String {
        val winner = selectBestBeam(beams, hasVisualMatchesContext)
        return normalize(winner, hasVisualMatchesContext)
    }

    fun normalize(rawTranscript: String, hasVisualMatchesContext: Boolean = false): String {
        val slashStripped = stripTrailingSlashes(rawTranscript)
        var text = ChronosTemporalParser.normalizeInput(slashStripped)
        if (text.isBlank()) return ""

        text = text.replace(Regex("""\b(?:rupees|rs\.?)\s+(\d[\d,]*(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE), "₹$1")
        // Common offline English ASR phonetic fixes (groceries & Indian-English time cues)
        text = text.replace(Regex("""\b(?:to\s+matos?|to\s+matoes|to\s+ma\s+toes?|tmatos?)\b""", RegexOption.IGNORE_CASE), "tomatoes")
        text = text.replace(Regex("""\b(?:aitim|8\s+team|eight\s+team)\b""", RegexOption.IGNORE_CASE), "8 pm")
        text = text.replace(Regex("""\bact\s+around\b""", RegexOption.IGNORE_CASE), "at around")

        // Real device-log ASR repairs (strictly context-gated so genuine English isn't altered)
        text = text.replace(Regex("""(\d+)\s+to\s+(\d+)\s+days?\s+park\b""", RegexOption.IGNORE_CASE), "$1 to $2 days back")
        text = text.replace(Regex("""\b(\d+(?:\.\d+)?)\s+us\s+(?:back|bag)\b""", RegexOption.IGNORE_CASE), "$1 years back")
        text = text.replace(Regex("""\b(\d+(?:\.\d+)?)\s+years?\s+bag\b""", RegexOption.IGNORE_CASE), "$1 years back")
        text = text.replace(
            Regex("""\b(don't|do\s+not)\s+need\s+that\s+(?:exercise|accessories)\s+(?:of|for)\s+now\b""", RegexOption.IGNORE_CASE),
            "$1 need that access for now"
        )
        text = text.replace(
            Regex("""\bneed\s+that\s+(?:exercise|accessories)\s+for\s+now\b""", RegexOption.IGNORE_CASE),
            "need that access for now"
        )
        text = text.replace(
            Regex("""\bshow\s+me\s+delhi\s+(?:a\s+)?recent\b""", RegexOption.IGNORE_CASE),
            "show me daily recent"
        )
        text = text.replace(
            Regex("""\bnone\s+of\s+(?:10|ten)\s+(?:matri|matrix|them|these|those)\s+match(?:es)?(?:\s+through\s+that)?\b""", RegexOption.IGNORE_CASE),
            "none of them match"
        )
        text = text.replace(
            Regex("""\bnone\s+of\s+(?:10|ten)\s+match(?:es)?\b""", RegexOption.IGNORE_CASE),
            "none of them match"
        )
        text = text.replace(
            Regex("""\b(go(?:ing)?\s+to\s+|at\s+the\s+|hit\s+the\s+)(?:jain|jen)\b""", RegexOption.IGNORE_CASE),
            "$1gym"
        )
        text = text.replace(Regex("""\bin\s+my\s+(?:true|through)\s+camera\b""", RegexOption.IGNORE_CASE), "through my camera")
        text = text.replace(Regex("""\btrue\s+camera\b""", RegexOption.IGNORE_CASE), "through camera")
        text = text.replace(Regex("""\busely\s+right\b""", RegexOption.IGNORE_CASE), "usually write")
        text = text.replace(Regex("""\bgive\s+me\s+a\s+the\s+(photos?|images?|pictures?)\b""", RegexOption.IGNORE_CASE), "give me the $1")
        text = text.replace(Regex("""\bslideshall\b""", RegexOption.IGNORE_CASE), "SlideShare")

        if (Regex("""\b(?:bye|thank\s+you|thank\s+u)\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            text = text.replace(Regex("""\btake\s+a\s+deep\b""", RegexOption.IGNORE_CASE), "take care")
        }

        val hasMedia = hasVisualMatchesContext || mediaContextRegex.containsMatchIn(text)
        if (hasMedia) {
            text = text.replace(Regex("""\b(\d+)\s+to\s+(\d+)\s+mhz\b""", RegexOption.IGNORE_CASE), "$1 to $2 images")
            text = text.replace(Regex("""\b(in|from|check)\s+the\s+world\b""", RegexOption.IGNORE_CASE), "$1 the vault")
            // "1 to 1.5 years back" spoken quickly gets fused into "11.5 years back" in photo queries
            text = text.replace(
                Regex("""\b(around|about|somehow\s+around)\s+11\.5\s+years?\s+(back|ago)\b""", RegexOption.IGNORE_CASE),
                "$1 1.5 years $2"
            )
        }

        if (techContextRegex.containsMatchIn(text)) {
            text = text.replace(Regex("""\bmillilit(?:er|re)s?\b""", RegexOption.IGNORE_CASE), "ML")
            // A technical topic alone is insufficient evidence to rewrite a comparison.
            text = text.replace(Regex("""\bML\s+and\s+equal\b""", RegexOption.IGNORE_CASE), "ML and SQL")
        }

        if (workContextRegex.containsMatchIn(text)) {
            text = text.replace(Regex("""\bonly\s+go\b""", RegexOption.IGNORE_CASE), "on the go")
        }

        text = text.replace(Regex("""\baaj\b""", RegexOption.IGNORE_CASE), "today")
        if (Regex("""\bkal\b""", RegexOption.IGNORE_CASE).containsMatchIn(text)) {
            val replacement = if (pastTenseHindiCueRegex.containsMatchIn(text)) "yesterday" else "tomorrow"
            text = text.replace(Regex("""\bkal\b""", RegexOption.IGNORE_CASE), replacement)
        }
        return text
    }

    /**
     * Fast detection when the user rejects the just-shown VisualMatches strip
     * so Orbit replies immediately instead of freezing 38s rotating Gemma.
     */
    fun isVisualMatchRejection(text: String): Boolean {
        val clean = text.trim()
        if (clean.isBlank()) return false
        return Regex(
            """\b(?:none\s+of\s+(?:them|these|those)\s+match(?:es)?|not\s+(?:the\s+)?one\s+(?:which\s+)?i(?:'m|\s+am)?\s+looking\s+for|wrong\s+(?:photo|image|pic|screenshot|document|one)s?|not\s+these\s+(?:photos?|images?|ones?)|not\s+this\s+one)\b""",
            RegexOption.IGNORE_CASE
        ).containsMatchIn(clean)
    }
}
