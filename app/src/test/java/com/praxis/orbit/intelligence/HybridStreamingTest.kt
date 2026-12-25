package com.praxis.orbit.intelligence

import com.praxis.orbit.voice.StreamingTtsBuffer
import org.junit.Assert.assertEquals
import org.junit.Test

class HybridStreamingTest {

    @Test
    fun `streaming tts buffer flushes first sentence immediately while second streams`() {
        val spoken = mutableListOf<String>()
        val buffer = StreamingTtsBuffer { spoken += it }

        buffer.appendToken("Oh no Chirag, ")
        buffer.appendToken("that sounds really tough. ")
        assertEquals(1, spoken.size)
        assertEquals("Oh no Chirag, that sounds really tough.", spoken[0])

        buffer.appendToken("Want to talk through what happened?")
        buffer.flushRemaining()
        assertEquals(2, spoken.size)
        assertEquals("Want to talk through what happened?", spoken[1])
    }

    @Test
    fun `extracts streamed text cleanly from Gemini SSE chunk`() {
        val chunk = """{"candidates":[{"content":{"parts":[{"text":"Hey Chirag, "}],"role":"model"}}]}"""
        assertEquals("Hey Chirag, ", StreamingByokSLMEngine.extractTextFromSseChunk(chunk))
    }
}
