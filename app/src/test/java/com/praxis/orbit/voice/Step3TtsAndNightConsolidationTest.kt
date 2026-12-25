package com.praxis.orbit.voice

import com.praxis.orbit.companion.CounterfactualNightWorker
import com.praxis.orbit.memory.LedgerCommitment
import com.praxis.orbit.memory.LedgerTurn
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class Step3TtsAndNightConsolidationTest {

    @Test
    fun `neural TTS lexicon guard handles standard English cleanly and delegates unknown contact names`() {
        val sampleLexicon = setOf("your", "schedule", "for", "today", "is", "wide", "open", "calling", "now")
        assertTrue(SherpaNeuralTtsEngine.checkLexiconCoverage("Your schedule for today is wide open!", sampleLexicon))
        assertFalse(
            "Unknown local contact 'Mredhul' must fall back to Android TTS so it is never swallowed",
            SherpaNeuralTtsEngine.checkLexiconCoverage("Calling Mredhul now.", sampleLexicon)
        )
    }

    @Test
    fun `nightly Gemma 4 consolidation parser extracts morning check-in and durable LifeGraph facts`() {
        val raw = """
            MORNING: Good morning! Want to knock out the pitch deck before calling Aman at 8?
            FACT: PROJECT | Pitch Deck | Deferred twice; block 10 focused minutes this morning.
            FACT: PERSON | Aman | Scheduled follow-up call at 8 PM tonight.
            FACT: PREFERENCE | Morning Workouts | Prefers 6:30 AM alarm slot on weekdays.
        """.trimIndent()

        val outcome = CounterfactualNightWorker.parseNightlyConsolidation(raw)
        assertTrue(outcome.morningReflection.contains("pitch deck"))
        assertEquals(3, outcome.extractedFacts.size)
        assertEquals("PROJECT", outcome.extractedFacts[0].type)
        assertEquals("Pitch Deck", outcome.extractedFacts[0].title)
        assertEquals("PERSON", outcome.extractedFacts[1].type)
        assertEquals("PREFERENCE", outcome.extractedFacts[2].type)

        val prompt = CounterfactualNightWorker.buildNightlyConsolidationPrompt(
            summaries = emptyList(),
            postponements = emptyList(),
            dueDecisions = emptyList(),
            ledgerCommitments = listOf(LedgerCommitment("Reminder", "8:00 PM", "Call Aman")),
            ledgerTurns = listOf(LedgerTurn("User", "Remind me at 8 PM to call Aman"))
        )
        assertTrue(prompt.contains("Call Aman"))
        assertTrue(prompt.contains("MORNING:"))
        assertTrue(prompt.contains("FACT:"))
    }
}
