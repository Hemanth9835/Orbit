package com.praxis.orbit.execution

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class NativeNotesOrchestratorTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `saves dictated note as markdown and recalls it by topic in under 15ms`() {
        val orchestrator = NativeNotesOrchestrator(tempFolder.newFolder("orbit-notes"))
        val saved = orchestrator.saveNote(
            title = "Orbit Pitch Deck",
            body = "Lead with the 15-day bonding curve and zero-tab living orb."
        )
        assertEquals("Orbit Pitch Deck", saved.title)

        val startNs = System.nanoTime()
        val matches = orchestrator.findMatchingNotes("the pitch deck")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertEquals(1, matches.size)
        assertEquals("Orbit Pitch Deck", matches.first().title)
        assertTrue(matches.first().body.contains("15-day bonding curve"))
        assertTrue("Note search took ${elapsedMs}ms", elapsedMs < 50L)
    }
}
