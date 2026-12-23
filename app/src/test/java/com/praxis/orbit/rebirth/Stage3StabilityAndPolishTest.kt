package com.praxis.orbit.rebirth

import com.praxis.orbit.intelligence.LiteRtGpuSLMEngine
import com.praxis.orbit.vault.GalleryDocumentIndexer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class Stage3StabilityAndPolishTest {

    @Test
    fun extractsPinnedActiveDocumentAcrossRotations() {
        val context = """
            Personality: warm
            Active Document: 1000227232.jpg (E-Way Bill) [Valid Until: 22/12/2026] — E-Way Bill No 451234567890
            Today's Calendar: No events.
        """.trimIndent()
        val pinned = LiteRtGpuSLMEngine.extractActiveDocumentLine(context)
        assertEquals(
            "Active Document: 1000227232.jpg (E-Way Bill) [Valid Until: 22/12/2026] — E-Way Bill No 451234567890",
            pinned
        )
        assertNull(LiteRtGpuSLMEngine.extractActiveDocumentLine("Today's Calendar: No events."))
    }

    @Test
    fun trimsOversizedDeltaDigestAtLineBoundary() {
        val lines = (1..25).joinToString("\n") { "- Reminder: Item number $it scheduled at 6:00 PM today for review" }
        val trimmed = LiteRtGpuSLMEngine.trimCompactDigest(lines, maxChars = 220)
        assertTrue(trimmed.length <= 220)
        assertTrue(trimmed.startsWith("- Reminder: Item number 1"))
    }

    @Test
    fun galleryOcrBatchLimitRespectsMemoryPressure() {
        assertEquals(0, GalleryDocumentIndexer.selectBatchLimit(availableMb = 500L, isLowMemory = false))
        assertEquals(0, GalleryDocumentIndexer.selectBatchLimit(availableMb = 2000L, isLowMemory = true))
        assertEquals(10, GalleryDocumentIndexer.selectBatchLimit(availableMb = 950L, isLowMemory = false))
        assertEquals(20, GalleryDocumentIndexer.selectBatchLimit(availableMb = 2400L, isLowMemory = false))
    }
}
