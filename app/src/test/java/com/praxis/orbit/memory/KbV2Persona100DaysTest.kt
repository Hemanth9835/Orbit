package com.praxis.orbit.memory

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KbV2Persona100DaysTest {

    @Test
    fun `persona 1 100-day longitudinal replay enforces causal expiry, recency, and 180-token budget`() {
        val kb = KbV2Engine(storageFile = null)
        val user = kb.upsertEntity(KbEntityType.PERSON, "Chirag", aliases = setOf("me"))
        val isha = kb.upsertEntity(KbEntityType.PERSON, "Isha")
        val bhavneet = kb.upsertEntity(KbEntityType.PERSON, "Bhavneet", aliases = setOf("puffineet"))

        val baseTs = 1_797_300_000_000L
        // Seed a stale 15-day-old background reminder ("Call friend")
        kb.upsertEdge(
            srcId = user.id,
            rel = KbRelType.SCHEDULED_AT,
            dstLabel = "Call friend",
            status = KbEdgeStatus.OPEN,
            recurrence = KbRecurrenceType.DAILY,
            nowMs = baseTs - 15L * 86_400_000L
        )

        var totalEvents = 0
        for (day in 1..100) {
            val dTs = baseTs + (day - 1L) * 86_400_000L

            // 1. Morning VOICE_QUERY
            totalEvents++
            val morningSub = kb.compileSubGraph("What is my plan for today?", nowMs = dTs + 8 * 3_600_000L)
            assertTrue("Day $day subgraph exceeded 720 chars: ${morningSub.length}", morningSub.length <= KbV2Engine.MAX_SUBGRAPH_CHARS)
            if (day > 1 && (day - 1) % 5 == 1) {
                assertFalse("Yesterday's bouquet errand leaked onto Day $day", morningSub.contains("Buy bouquet for Isha (Day ${day - 1})"))
            }

            // 2. Causal pair every 5 days
            if (day % 5 == 1) {
                totalEvents++
                val parent = kb.upsertEdge(
                    srcId = isha.id,
                    rel = KbRelType.SCHEDULED_AT,
                    dstLabel = "Meet Isha (Day $day) @ 5:00 PM",
                    status = KbEdgeStatus.OPEN,
                    validToMs = dTs + 17 * 3_600_000L,
                    recurrence = KbRecurrenceType.ONCE,
                    nowMs = dTs + 10 * 3_600_000L
                )
                kb.upsertEdge(
                    srcId = isha.id,
                    rel = KbRelType.DEPENDS_ON,
                    dstLabel = "Buy bouquet for Isha (Day $day) @ 4:30 PM",
                    status = KbEdgeStatus.OPEN,
                    validToMs = dTs + 16 * 3_600_000L + 1_800_000L,
                    recurrence = KbRecurrenceType.ONCE,
                    parentEdgeId = parent.id,
                    nowMs = dTs + 10 * 3_600_000L
                )
            }

            // 3. Fresh high-recency errand competing with stale reminder
            if (day % 7 == 3) {
                totalEvents++
                val queryTs = dTs + 17 * 3_600_000L + 45 * 60_000L
                kb.upsertEdge(
                    srcId = user.id,
                    rel = KbRelType.SCHEDULED_AT,
                    dstLabel = "Buy groceries tonight",
                    status = KbEdgeStatus.OPEN,
                    validToMs = dTs + 23 * 3_600_000L,
                    recurrence = KbRecurrenceType.ONCE,
                    nowMs = queryTs
                )
                val sub = kb.compileSubGraph("Remind me what Chirag needs to do tonight", nowMs = queryTs + 60_000L)
                assertTrue("Fresh groceries task missing on Day $day: $sub", sub.contains("Buy groceries tonight"))
            }

            // 4. Hinglish ASR alias check
            if (day in listOf(2, 18, 42, 75)) {
                totalEvents++
                kb.upsertEdge(
                    srcId = bhavneet.id,
                    rel = KbRelType.OWNS_DOC,
                    dstLabel = "transformer_whiteboard.jpg",
                    status = KbEdgeStatus.OPEN,
                    nowMs = dTs + 14 * 3_600_000L
                )
                val sub = kb.compileSubGraph("send whiteboard to puffineet", nowMs = dTs + 14 * 3_600_000L + 60_000L)
                assertTrue("Alias puffineet->Bhavneet failed on Day $day", sub.contains("Bhavneet"))
            }

            // 5. Day 47 contradiction & habit shift
            if (day == 47) {
                totalEvents++
                kb.upsertEdge(
                    srcId = user.id,
                    rel = KbRelType.SCHEDULED_AT,
                    dstLabel = "Fintech prep",
                    status = KbEdgeStatus.EXPIRED,
                    nowMs = dTs + 23 * 3_600_000L
                )
                kb.upsertEdge(
                    srcId = user.id,
                    rel = KbRelType.PREFERS,
                    dstLabel = "ML study block @ 10:00 PM",
                    status = KbEdgeStatus.OPEN,
                    recurrence = KbRecurrenceType.HABIT,
                    nowMs = dTs + 23 * 3_600_000L,
                    expirePriorSameRel = true
                )
            }

            // 6. Nightly consolidation (02:00 next day)
            totalEvents++
            kb.expirePastDue(nowMs = dTs + 26 * 3_600_000L)
        }

        assertTrue("Expected 239 simulated events, got $totalEvents", totalEvents == 239)
    }
}
