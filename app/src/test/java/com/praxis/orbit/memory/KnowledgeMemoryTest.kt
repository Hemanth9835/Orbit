package com.praxis.orbit.memory

import org.junit.Assert.assertEquals
import org.junit.Test

class KnowledgeMemoryTest {

    @Test
    fun `sanitizes FTS query into prefix tokens`() {
        assertEquals("dentist* december*", KnowledgeMemoryManager.sanitizeFtsQuery("dentist, december!"))
        assertEquals("", KnowledgeMemoryManager.sanitizeFtsQuery("   "))
    }
}
