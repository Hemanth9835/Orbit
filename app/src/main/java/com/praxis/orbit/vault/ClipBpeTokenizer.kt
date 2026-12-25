package com.praxis.orbit.vault

import org.json.JSONObject
import java.io.File
import java.util.Locale

/**
 * Pure-Kotlin OpenAI CLIP / MobileCLIP-S0 Byte-Pair Encoding (BPE) Tokenizer.
 * Loads directly from HuggingFace `tokenizer.json` (`model.vocab` + `model.merges` + `added_tokens`)
 * with zero external libraries.
 *
 * Produces `[BOS=49406] + tokens + [EOS=49407] + [PAD=0...]` padded/truncated to 77 `Long` IDs.
 */
class ClipBpeTokenizer(
    private val vocab: Map<String, Int>,
    private val bpeRanks: Map<Pair<String, String>, Int>,
    private val bosTokenId: Int = 49406,
    private val eosTokenId: Int = 49407,
    private val padTokenId: Int = 0,
    val contextLength: Int = 77
) {
    private val byteEncoder: Map<Int, Char> = buildByteEncoder()
    private val cache = HashMap<String, String>(512)
    private val preTokenRegex = Regex(
        """<\|startoftext\|>|<\|endoftext\|>|'s|'t|'re|'ve|'m|'ll|'d|[\p{L}]+|[\p{N}]|[^\s\p{L}\p{N}]+""",
        RegexOption.IGNORE_CASE
    )

    fun encode(text: String): LongArray {
        val out = LongArray(contextLength) { padTokenId.toLong() }
        val ids = ArrayList<Int>(contextLength)
        ids.add(bosTokenId)

        val normalized = text
            .replace(Regex("""\s+"""), " ")
            .trim()
            .lowercase(Locale.ROOT)

        for (match in preTokenRegex.findAll(normalized)) {
            val rawTok = match.value
            if (rawTok == "<|startoftext|>") {
                ids.add(bosTokenId)
                continue
            }
            if (rawTok == "<|endoftext|>") {
                ids.add(eosTokenId)
                continue
            }
            val encodedBytes = buildString {
                for (b in rawTok.toByteArray(Charsets.UTF_8)) {
                    append(byteEncoder[b.toInt() and 0xFF] ?: continue)
                }
            }
            val bpeTokens = bpe(encodedBytes).split(' ')
            for (bt in bpeTokens) {
                if (bt.isNotEmpty()) {
                    val tid = vocab[bt] ?: continue
                    ids.add(tid)
                    if (ids.size >= contextLength - 1) break
                }
            }
            if (ids.size >= contextLength - 1) break
        }
        ids.add(eosTokenId)

        val copyCount = ids.size.coerceAtMost(contextLength)
        for (i in 0 until copyCount) {
            out[i] = ids[i].toLong()
        }
        return out
    }

    fun buildAttentionMask(inputIds: LongArray): LongArray {
        val mask = LongArray(inputIds.size)
        for (i in inputIds.indices) {
            mask[i] = 1L
            if (inputIds[i] == eosTokenId.toLong()) break
        }
        return mask
    }

    private fun bpe(token: String): String {
        cache[token]?.let { return it }
        if (token.isEmpty()) return ""
        val word = ArrayList<String>(token.length)
        for (i in 0 until token.length - 1) {
            word.add(token[i].toString())
        }
        word.add("${token.last()}</w>")

        while (word.size > 1) {
            var bestRank = Int.MAX_VALUE
            var bestPair: Pair<String, String>? = null
            for (i in 0 until word.size - 1) {
                val p = word[i] to word[i + 1]
                val r = bpeRanks[p]
                if (r != null && r < bestRank) {
                    bestRank = r
                    bestPair = p
                }
            }
            val pair = bestPair ?: break
            val (first, second) = pair
            val merged = ArrayList<String>(word.size)
            var i = 0
            while (i < word.size) {
                if (i < word.size - 1 && word[i] == first && word[i + 1] == second) {
                    merged.add(first + second)
                    i += 2
                } else {
                    merged.add(word[i])
                    i += 1
                }
            }
            word.clear()
            word.addAll(merged)
        }
        val joined = word.joinToString(" ")
        if (cache.size < 2048) cache[token] = joined
        return joined
    }

    companion object {
        fun fromTokenizerJsonFile(file: File): ClipBpeTokenizer? {
            if (!file.exists() || file.length() < 10_000L) return null
            return runCatching {
                fromTokenizerJsonString(file.readText(Charsets.UTF_8))
            }.getOrNull()
        }

        fun fromTokenizerJsonString(rawJson: String): ClipBpeTokenizer {
            val root = JSONObject(rawJson)
            val model = root.getJSONObject("model")
            val vocabObj = model.getJSONObject("vocab")
            val vocab = HashMap<String, Int>(vocabObj.length())
            val keys = vocabObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                vocab[k] = vocabObj.getInt(k)
            }

            val mergesArr = model.getJSONArray("merges")
            val bpeRanks = HashMap<Pair<String, String>, Int>(mergesArr.length())
            for (i in 0 until mergesArr.length()) {
                val entry = mergesArr.get(i)
                val pair = when (entry) {
                    is String -> {
                        val sp = entry.indexOf(' ')
                        if (sp <= 0 || sp >= entry.length - 1) continue
                        entry.substring(0, sp) to entry.substring(sp + 1)
                    }
                    is org.json.JSONArray -> {
                        if (entry.length() < 2) continue
                        entry.getString(0) to entry.getString(1)
                    }
                    else -> continue
                }
                bpeRanks[pair] = i
            }

            var bos = 49406
            var eos = 49407
            val added = root.optJSONArray("added_tokens")
            if (added != null) {
                for (i in 0 until added.length()) {
                    val tok = added.optJSONObject(i) ?: continue
                    when (tok.optString("content")) {
                        "<|startoftext|>" -> bos = tok.optInt("id", bos)
                        "<|endoftext|>" -> eos = tok.optInt("id", eos)
                    }
                }
            }
            val pad = vocab["!"] ?: 0
            return ClipBpeTokenizer(
                vocab = vocab,
                bpeRanks = bpeRanks,
                bosTokenId = bos,
                eosTokenId = eos,
                padTokenId = pad,
                contextLength = 77
            )
        }

        private fun buildByteEncoder(): Map<Int, Char> {
            val bs = mutableListOf<Int>()
            for (c in '!'.code..'~'.code) bs.add(c)
            for (c in '¡'.code..'¬'.code) bs.add(c)
            for (c in '®'.code..'ÿ'.code) bs.add(c)
            val cs = bs.toMutableList()
            var n = 0
            for (b in 0..255) {
                if (b !in bs) {
                    bs.add(b)
                    cs.add(256 + n)
                    n++
                }
            }
            return bs.indices.associate { idx -> bs[idx] to cs[idx].toChar() }
        }
    }
}
