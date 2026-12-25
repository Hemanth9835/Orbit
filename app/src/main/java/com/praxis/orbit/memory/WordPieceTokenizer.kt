package com.praxis.orbit.memory

import java.io.File
import java.text.Normalizer
import java.util.Locale

data class TokenizedBertInput(
    val inputIds: IntArray,
    val attentionMask: IntArray,
    val tokenTypeIds: IntArray
)

/**
 * Pure-Kotlin BERT WordPiece tokenizer matching `sentence-transformers/all-MiniLM-L6-v2` `vocab.txt`.
 * Produces `[CLS] ...tokens... [SEP]` padded/truncated to `maxSeqLength` (default 128).
 */
class WordPieceTokenizer(
    private val vocab: Map<String, Int>,
    val maxSeqLength: Int = DEFAULT_SEQ_LEN
) {
    private val unkId = vocab[UNK_TOKEN] ?: 100
    private val clsId = vocab[CLS_TOKEN] ?: 101
    private val sepId = vocab[SEP_TOKEN] ?: 102
    private val padId = vocab[PAD_TOKEN] ?: 0

    fun tokenize(text: String, seqLength: Int = maxSeqLength): TokenizedBertInput {
        val ids = IntArray(seqLength) { padId }
        val mask = IntArray(seqLength) { 0 }
        val typeIds = IntArray(seqLength) { 0 }

        val pieces = ArrayList<Int>(seqLength)
        pieces += clsId

        val words = basicTokenize(text)
        for (word in words) {
            if (pieces.size >= seqLength - 1) break
            val subIds = wordPieceSplit(word)
            for (sid in subIds) {
                if (pieces.size >= seqLength - 1) break
                pieces += sid
            }
        }
        pieces += sepId

        for (i in pieces.indices) {
            ids[i] = pieces[i]
            mask[i] = 1
        }
        return TokenizedBertInput(ids, mask, typeIds)
    }

    private fun basicTokenize(text: String): List<String> {
        val normalized = Normalizer.normalize(text.lowercase(Locale.ROOT), Normalizer.Form.NFD)
            .replace(Regex("""\p{Mn}+"""), "")
        val out = ArrayList<String>()
        val sb = StringBuilder()
        for (ch in normalized) {
            when {
                ch.isWhitespace() -> {
                    if (sb.isNotEmpty()) {
                        out += sb.toString()
                        sb.setLength(0)
                    }
                }
                isPunctuation(ch) -> {
                    if (sb.isNotEmpty()) {
                        out += sb.toString()
                        sb.setLength(0)
                    }
                    out += ch.toString()
                }
                else -> sb.append(ch)
            }
        }
        if (sb.isNotEmpty()) out += sb.toString()
        return out
    }

    private fun wordPieceSplit(word: String): List<Int> {
        if (word.length > 64) return listOf(unkId)
        val subIds = ArrayList<Int>()
        var start = 0
        while (start < word.length) {
            var end = word.length
            var matchedId: Int? = null
            while (start < end) {
                val sub = if (start == 0) {
                    word.substring(start, end)
                } else {
                    "##" + word.substring(start, end)
                }
                val id = vocab[sub]
                if (id != null) {
                    matchedId = id
                    break
                }
                end--
            }
            if (matchedId == null) {
                return listOf(unkId)
            }
            subIds += matchedId
            start = end
        }
        return subIds
    }

    private fun isPunctuation(ch: Char): Boolean {
        val cp = ch.code
        if ((cp in 33..47) || (cp in 58..64) || (cp in 91..96) || (cp in 123..126)) return true
        return when (Character.getType(ch)) {
            Character.CONNECTOR_PUNCTUATION.toInt(),
            Character.DASH_PUNCTUATION.toInt(),
            Character.START_PUNCTUATION.toInt(),
            Character.END_PUNCTUATION.toInt(),
            Character.INITIAL_QUOTE_PUNCTUATION.toInt(),
            Character.FINAL_QUOTE_PUNCTUATION.toInt(),
            Character.OTHER_PUNCTUATION.toInt() -> true
            else -> false
        }
    }

    companion object {
        const val DEFAULT_SEQ_LEN = 128
        const val PAD_TOKEN = "[PAD]"
        const val UNK_TOKEN = "[UNK]"
        const val CLS_TOKEN = "[CLS]"
        const val SEP_TOKEN = "[SEP]"

        fun fromVocabFile(vocabFile: File, maxSeqLength: Int = DEFAULT_SEQ_LEN): WordPieceTokenizer? {
            if (!vocabFile.exists() || vocabFile.length() < 10_000L) return null
            val map = HashMap<String, Int>(32_768)
            var idx = 0
            vocabFile.bufferedReader(Charsets.UTF_8).useLines { lines ->
                lines.forEach { raw ->
                    val tok = raw.trimEnd('\r', '\n')
                    if (tok.isNotEmpty()) {
                        map[tok] = idx
                    }
                    idx++
                }
            }
            return if (map.containsKey(CLS_TOKEN) && map.containsKey(SEP_TOKEN)) {
                WordPieceTokenizer(map, maxSeqLength)
            } else null
        }
    }
}
