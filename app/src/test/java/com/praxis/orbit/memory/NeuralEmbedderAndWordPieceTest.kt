package com.praxis.orbit.memory

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NeuralEmbedderAndWordPieceTest {

    @After
    fun tearDown() {
        LocalSemanticEmbedder.attachNeuralDelegate(null)
    }

    @Test
    fun `wordpiece tokenizer produces CLS SEP attention mask and subwords cleanly`() {
        val vocab = mapOf(
            "[PAD]" to 0,
            "[UNK]" to 100,
            "[CLS]" to 101,
            "[SEP]" to 102,
            "call" to 2655,
            "un" to 4895,
            "##happy" to 12345,
            "aman" to 29000
        )
        val tok = WordPieceTokenizer(vocab, maxSeqLength = 12)
        val encoded = tok.tokenize("Call Aman unhappy!")

        assertEquals(12, encoded.inputIds.size)
        assertEquals(12, encoded.attentionMask.size)
        // [CLS], "call", "aman", "un", "##happy", [UNK] for '!', [SEP]
        assertEquals(101, encoded.inputIds[0])
        assertEquals(2655, encoded.inputIds[1])
        assertEquals(29000, encoded.inputIds[2])
        assertEquals(4895, encoded.inputIds[3])
        assertEquals(12345, encoded.inputIds[4])
        assertEquals(102, encoded.inputIds[6])
        assertEquals(0, encoded.inputIds[7])

        assertEquals(1, encoded.attentionMask[6])
        assertEquals(0, encoded.attentionMask[7])
    }

    @Test
    fun `extractSentenceEmbedding pools masked tokens and quantizes INT8 cosine accurately`() {
        val seqLen = 4
        val dim = 384
        val tokenLevel = FloatArray(seqLen * dim)
        // Token 0 ([CLS]): 1f, Token 1 ("rent"): 3f, Padding tokens 2 & 3: 100f (must be ignored by mask!)
        for (d in 0 until dim) {
            tokenLevel[d] = 1f
            tokenLevel[dim + d] = 3f
            tokenLevel[2 * dim + d] = 100f
            tokenLevel[3 * dim + d] = 100f
        }
        val mask = intArrayOf(1, 1, 0, 0)
        val pooled = NeuralMiniLmEmbedder.extractSentenceEmbedding(tokenLevel, mask, seqLen, dim)
        assertNotNull(pooled)
        assertEquals(2.0f, pooled!![0], 0.0001f)

        val q = NeuralMiniLmEmbedder.quantizeL2Normalized(pooled, modelVersion = 2)
        assertEquals(2, q.modelVersion)
        assertEquals(384, q.vectorInt8.size)
        assertEquals(1.0, LocalSemanticEmbedder.cosineSimilarity(q.vectorInt8, q.vectorInt8), 0.001)
    }

    @Test
    fun `local semantic embedder delegates seamlessly when neural embedder attached`() {
        assertEquals(1, LocalSemanticEmbedder.modelVersion)
        assertFalse(LocalSemanticEmbedder.isNeuralActive())

        val fakeNeural = object : SemanticEmbedder {
            override val dimensions: Int = 384
            override val modelVersion: Int = 2
            override fun embed(text: String) = QuantizedEmbedding(ByteArray(384) { 10 }, 0.1f, 2)
            override fun cosineSimilarity(a: ByteArray, b: ByteArray) = 0.99
        }
        LocalSemanticEmbedder.attachNeuralDelegate(fakeNeural)
        assertEquals(2, LocalSemanticEmbedder.modelVersion)
        assertTrue(LocalSemanticEmbedder.isNeuralActive())
        assertEquals(2, LocalSemanticEmbedder.embed("my rent agreement").modelVersion)
    }

    @Test
    fun `wordpiece tokenizer truncates oversized input cleanly with trailing SEP`() {
        val vocab = mapOf("[PAD]" to 0, "[UNK]" to 100, "[CLS]" to 101, "[SEP]" to 102, "aman" to 29000)
        val tok = WordPieceTokenizer(vocab, maxSeqLength = 5)
        val encoded = tok.tokenize("Aman Aman Aman Aman Aman Aman")

        assertEquals(5, encoded.inputIds.size)
        assertEquals(101, encoded.inputIds[0])
        assertEquals(29000, encoded.inputIds[1])
        assertEquals(29000, encoded.inputIds[2])
        assertEquals(29000, encoded.inputIds[3])
        assertEquals(102, encoded.inputIds[4])
        assertTrue(encoded.attentionMask.all { it == 1 })
    }
}
