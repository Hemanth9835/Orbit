package com.praxis.orbit.perception

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentPerceptionTest {

    private val manager = DocumentPerceptionManager()

    @Test
    fun `normalizes OCR text and extracts actionable lines`() {
        val raw = """
              Physics   Exam  on 15 December   at 9:00 AM  
              
              Chapter 3 notes
              Submit lab assignment tomorrow
        """.trimIndent()

        val result = manager.extractFromText("syllabus.txt", raw)
        assertEquals(3, result.normalizedText.lines().size)
        assertEquals(2, result.actionableLines.size)
        assertTrue(result.actionableLines[0].contains("Physics Exam"))
        assertTrue(result.actionableLines[1].contains("Submit lab assignment"))
    }
}
