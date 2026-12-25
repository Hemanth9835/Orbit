package com.praxis.orbit.voice

import org.junit.Assert.assertEquals
import org.junit.Test

class TranscriptPrecisionTest {
    @Test
    fun `keep valid comparisons and ordinary speech intact`() {
        listOf("In Python both values are equal", "the database fields must be equal",
            "you are usually right", "the query uses equal values").forEach {
            assertEquals(it, VoiceTranscriptNormalizer.normalize(it))
        }
    }

    @Test
    fun `retain narrow corrections for known recognition errors`() {
        assertEquals("prep for ML and SQL deep learning interview",
            VoiceTranscriptNormalizer.normalize("prep for milliliters and equal deep learning interview"))
        assertEquals("I usually write on the whiteboard",
            VoiceTranscriptNormalizer.normalize("I usely right on the whiteboard"))
    }
}
