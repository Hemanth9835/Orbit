package com.praxis.orbit.voice

/**
 * Buffers streamed LLM tokens and flushes the first natural clause (and each subsequent
 * complete sentence) immediately so TTS begins speaking while the rest of the reply decodes.
 */
class StreamingTtsBuffer(
    private val enableEarlyFirstClause: Boolean = true,
    private val minFirstClauseChars: Int = DEFAULT_MIN_FIRST_CLAUSE_CHARS,
    private val minFirstClauseWords: Int = DEFAULT_MIN_FIRST_CLAUSE_WORDS,
    private val onSentenceReady: (String) -> Unit
) {
    private val pending = StringBuilder()
    private var emittedCount: Int = 0

    fun hasEmitted(): Boolean = emittedCount > 0

    fun appendToken(token: String) {
        if (token.isEmpty()) return
        pending.append(token)
        flushCompleteChunks()
    }

    fun flushRemaining() {
        val tail = pending.toString().trim()
        pending.clear()
        if (tail.isNotEmpty()) {
            emittedCount++
            onSentenceReady(tail)
        }
    }

    private fun flushCompleteChunks() {
        while (true) {
            val text = pending.toString()
            val boundary = findBoundary(text)
            if (boundary == -1) break
            val chunk = text.substring(0, boundary + 1).trim()
            pending.delete(0, boundary + 1)
            if (chunk.isNotEmpty()) {
                emittedCount++
                onSentenceReady(chunk)
            }
        }
    }

    private fun findBoundary(text: String): Int {
        // 1. Always prefer a clean sentence boundary first when available
        val sentenceBoundary = findSentenceBoundary(text)
        if (sentenceBoundary != -1) return sentenceBoundary

        // 2. For the VERY FIRST spoken chunk only, flush early at a natural clause break
        //    so TTS overlaps decode latency without waiting for the full reply.
        if (enableEarlyFirstClause && emittedCount == 0) {
            return findFirstClauseBoundary(text)
        }
        return -1
    }

    private fun findSentenceBoundary(text: String): Int {
        for (i in text.indices) {
            val c = text[i]
            if (c == '.' || c == '!' || c == '?' || c == '\n') {
                if (c == '.') {
                    val prevIsDigit = i > 0 && text[i - 1].isDigit()
                    val nextIsDigit = i + 1 < text.length && text[i + 1].isDigit()
                    if (prevIsDigit && nextIsDigit) continue
                    if (isAbbreviationEnd(text, i)) continue
                }
                val atEnd = i == text.lastIndex
                val followedBySpace = !atEnd && text[i + 1].isWhitespace()
                if ((atEnd || followedBySpace) && i >= 12) {
                    return i
                }
            }
        }
        return -1
    }

    private fun findFirstClauseBoundary(text: String): Int {
        for (i in text.indices) {
            val c = text[i]
            if (c == ',' || c == ';' || c == ':' || c == '—' || c == '–') {
                // Guard digits/timestamps (e.g., "6:30", "68,500")
                val prevIsDigit = i > 0 && text[i - 1].isDigit()
                val nextIsDigit = i + 1 < text.length && text[i + 1].isDigit()
                if (prevIsDigit && nextIsDigit) continue

                val followedBySpace = i + 1 < text.length && text[i + 1].isWhitespace()
                if (!followedBySpace) continue

                val candidate = text.substring(0, i).trim()
                if (candidate.length >= minFirstClauseChars && countWords(candidate) >= minFirstClauseWords) {
                    return i
                }
            }
        }
        return -1
    }

    private fun countWords(text: String): Int =
        text.split(WHITESPACE_REGEX).count { it.isNotBlank() }

    private fun isAbbreviationEnd(text: String, dotIdx: Int): Boolean {
        val prefix = text.substring(0, dotIdx + 1).lowercase()
        return COMMON_ABBREVIATIONS.any { abbr ->
            prefix.endsWith(abbr) && (prefix.length == abbr.length || !prefix[prefix.length - abbr.length - 1].isLetter())
        }
    }

    companion object {
        const val DEFAULT_MIN_FIRST_CLAUSE_CHARS = 18
        const val DEFAULT_MIN_FIRST_CLAUSE_WORDS = 4
        private val WHITESPACE_REGEX = Regex("\\s+")
        private val COMMON_ABBREVIATIONS = listOf(
            "mr.", "mrs.", "ms.", "dr.", "prof.", "sr.", "jr.", "vs.", "etc.", "rs.",
            "a.m.", "p.m.", "e.g.", "i.e.", "u.s.", "no."
        )
    }
}
