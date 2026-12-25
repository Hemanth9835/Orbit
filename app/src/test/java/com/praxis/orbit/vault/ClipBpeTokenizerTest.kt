package com.praxis.orbit.vault

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ClipBpeTokenizerTest {

    @Test
    fun encodesRealMobileClipTokenizerJsonWithBosEosAndLength77() {
        val realTokFile = File(
            """C:\Users\HP\.gemini\antigravity\brain\7d560143-f414-4df7-9e4e-2ed31079512a\scratch\mobileclip_s0\tokenizer.json"""
        )
        if (!realTokFile.exists()) return
        val tokenizer = ClipBpeTokenizer.fromTokenizerJsonFile(realTokFile)
        assertTrue("Expected real tokenizer.json to load", tokenizer != null)
        val ids = tokenizer!!.encode("a whiteboard with transformer notes")
        assertEquals(77, ids.size)
        assertEquals(49406L, ids[0]) // <|startoftext|>
        val eosIdx = ids.indexOf(49407L) // <|endoftext|>
        assertTrue("EOS token must appear after content tokens", eosIdx in 4..20)
        // Everything after EOS is pad (0)
        assertTrue(ids.drop(eosIdx + 1).all { it == 0L })

        val mask = tokenizer.buildAttentionMask(ids)
        assertEquals(1L, mask[0])
        assertEquals(1L, mask[eosIdx])
        assertEquals(0L, mask[eosIdx + 1])
    }

    @Test
    fun int8CosineSimilarityMatchesIdenticalAndOrthogonalVectors() {
        val v1 = VisualClipEngine.encodeInt8Vector(floatArrayOf(1f, 2f, 3f, 4f))
        val v2 = VisualClipEngine.encodeInt8Vector(floatArrayOf(1f, 2f, 3f, 4f))
        val vOrth = VisualClipEngine.encodeInt8Vector(floatArrayOf(-2f, 1f, 0f, 0f))

        assertTrue(VisualClipEngine.cosineSimilarityInt8(v1, v2) > 0.99)
        assertTrue(kotlin.math.abs(VisualClipEngine.cosineSimilarityInt8(v1, vOrth)) < 0.05)
    }
}
