package com.praxis.orbit.retrieval

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FullDeviceMediaAndCallTest {

    @Test
    fun extractsFlexibleTokensIgnoringMediaFillerWords() {
        val tokens = PhoneMediaFinder.extractSearchTokens("find my meeting audio recording")
        assertEquals(listOf("meeting"), tokens)

        val pdfTokens = PhoneMediaFinder.extractSearchTokens("open my bike insurance pdf")
        assertEquals(listOf("bike", "insurance"), pdfTokens)

        assertTrue(PhoneMediaFinder.matchesTokens("Honda_Bike_Policy_2026.pdf", pdfTokens))
        assertTrue(PhoneMediaFinder.matchesTokens("meeting_dec20.m4a", tokens))
        assertFalse(PhoneMediaFinder.matchesTokens("vacation_beach.jpg", tokens))
    }

    @Test
    fun classifiesAudioVideoFilesAndPhotosCorrectly() {
        assertEquals(PhoneMediaKind.AUDIO, PhoneContextQueryEngine.resolveMediaKind("find my voice note from yesterday"))
        assertEquals(PhoneMediaKind.AUDIO, PhoneContextQueryEngine.resolveMediaKind("play meeting recording m4a"))
        assertEquals(PhoneMediaKind.AUDIO, PhoneContextQueryEngine.resolveMediaKind("search sound file"))
        assertEquals(PhoneMediaKind.VIDEO, PhoneContextQueryEngine.resolveMediaKind("find birthday video clip"))
        assertEquals(PhoneMediaKind.FILE, PhoneContextQueryEngine.resolveMediaKind("open my resume pdf"))
        assertEquals(PhoneMediaKind.FILE, PhoneContextQueryEngine.resolveMediaKind("show downloaded invoice document"))
        assertEquals(PhoneMediaKind.PHOTO, PhoneContextQueryEngine.resolveMediaKind("find whiteboard screenshot"))
    }
}
