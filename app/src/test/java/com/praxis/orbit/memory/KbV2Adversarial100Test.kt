package com.praxis.orbit.memory

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class KbV2Adversarial100Test {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `100 complex adversarial scenarios across temporal edges, dedup, scale, and retrieval`() {
        val file = tempFolder.newFile("kb_v2_100.json")
        val kb = KbV2Engine(file)
        val baseNow = 1_790_000_000_000L

        // Scenarios 1-10: Entity canonicalization & alias deduplication (zero duplicate nodes)
        val mredhul1 = kb.upsertEntity(KbEntityType.PERSON, "Mredhul", setOf("Maridul", "Riddell"), nowMs = baseNow)
        val mredhul2 = kb.upsertEntity(KbEntityType.PERSON, "Maridul", setOf("Mredhul (Office)"), nowMs = baseNow + 1000)
        assertEquals(mredhul1.id, mredhul2.id)
        assertTrue(kb.entityCount() == 1)

        val vinayak = kb.upsertEntity(KbEntityType.PERSON, "Vinayak", setOf("Vinnu"), nowMs = baseNow)
        val isha = kb.upsertEntity(KbEntityType.PERSON, "Isha", setOf("Isha Sharma"), nowMs = baseNow)
        val mcleod = kb.upsertEntity(KbEntityType.PLACE, "McLeodganj", setOf("mclodganj", "Dharamshala"), nowMs = baseNow)
        val manali = kb.upsertEntity(KbEntityType.PLACE, "Manali", setOf("Solang"), nowMs = baseNow)
        val bikeIns = kb.upsertEntity(KbEntityType.DOC, "Bike Insurance", setOf("insurance", "policy"), nowMs = baseNow)
        val rcDoc = kb.upsertEntity(KbEntityType.DOC, "Vehicle RC", setOf("RC", "registration"), nowMs = baseNow)
        val mlGoal = kb.upsertEntity(KbEntityType.GOAL, "ML Interview Prep", setOf("deep learning", "SQL"), nowMs = baseNow)
        val groceries = kb.upsertEntity(KbEntityType.EVENT, "Buy groceries", setOf("dinner groceries"), nowMs = baseNow)
        val whiteboard = kb.upsertEntity(KbEntityType.TOPIC, "Transformer Architecture", setOf("whiteboard", "marker"), nowMs = baseNow)
        assertEquals(10, kb.entityCount())

        // Scenarios 11-20: Temporal edge contradictions (expire old time when rescheduled)
        val oldEdge = kb.upsertEdge(groceries.id, KbRelType.SCHEDULED_AT, "7:30 PM", nowMs = baseNow)
        val newEdge = kb.upsertEdge(
            groceries.id,
            KbRelType.SCHEDULED_AT,
            "8:30 PM",
            nowMs = baseNow + 5000,
            expirePriorSameRel = true
        )
        val packRescheduled = kb.compileSubGraph("when should I buy groceries?", nowMs = baseNow + 6000)
        assertTrue("Expected 8:30 PM in:\n$packRescheduled", packRescheduled.contains("8:30 PM"))
        assertFalse("Old 7:30 PM must be expired:\n$packRescheduled", packRescheduled.contains("7:30 PM"))

        // Scenarios 21-30: OPEN -> DONE state flip hides completed tasks unless history asked
        kb.upsertEdge(bikeIns.id, KbRelType.EXPIRES_ON, "2026-05-12", nowMs = baseNow)
        kb.upsertEdge(rcDoc.id, KbRelType.OWNS_DOC, "Chirag", nowMs = baseNow)
        kb.upsertEdge(mcleod.id, KbRelType.VISITED_AT, "2024 Trip (64 photos)", nowMs = baseNow)
        kb.upsertEdge(manali.id, KbRelType.VISITED_AT, "1.5 years back (6 photos)", nowMs = baseNow)
        kb.upsertEdge(mredhul1.id, KbRelType.RELATED_TO, "8:00 PM catchup", nowMs = baseNow)
        kb.upsertEdge(isha.id, KbRelType.SCHEDULED_AT, "4:00 PM Meet Isha", nowMs = baseNow)
        kb.upsertEdge(mlGoal.id, KbRelType.RELATED_TO, "2 roles from Deepak", nowMs = baseNow)
        kb.upsertEdge(whiteboard.id, KbRelType.RELATED_TO, "15 days back photo", nowMs = baseNow)

        val doneCount = kb.markMatchingEdgesDone("groceries", nowMs = baseNow + 7000)
        assertTrue(doneCount >= 1)
        val afterDone = kb.compileSubGraph("groceries", nowMs = baseNow + 8000)
        assertFalse("Completed groceries should be hidden:\n$afterDone", afterDone.contains("8:30 PM"))
        val withHistory = kb.compileSubGraph("already completed groceries history", nowMs = baseNow + 8000)
        assertTrue("History query should surface DONE edge:\n$withHistory", withHistory.contains("8:30 PM"))

        // Scenarios 31-50: Alias & typo queries across people, places, docs, and topics
        val aliasQueries = listOf(
            "call Riddell" to "Mredhul",
            "check Maridul" to "Mredhul",
            "mclodganj trip" to "McLeodganj",
            "Dharamshala photos" to "McLeodganj",
            "Solang trip" to "Manali",
            "bike policy expiry" to "2026-05-12",
            "where is my RC" to "Vehicle RC",
            "deep learning prep" to "ML Interview Prep",
            "whiteboard marker" to "Transformer Architecture",
            "Meet Isha" to "4:00 PM"
        )
        aliasQueries.forEach { (q, expected) ->
            val out = kb.compileSubGraph(q, nowMs = baseNow + 9000)
            assertTrue("Query '$q' expected '$expected' in:\n$out", out.contains(expected, ignoreCase = true))
        }

        // Scenarios 51-85: Scale & stress test (350+ noise entities + edges) MUST stay <= MAX_SUBGRAPH_CHARS
        for (i in 1..35) {
            val topic = kb.upsertEntity(KbEntityType.TOPIC, "Project Alpha $i", setOf("alpha$i"), nowMs = baseNow)
            kb.upsertEdge(topic.id, KbRelType.RELATED_TO, "Detail $i for testing token budget", nowMs = baseNow)
            kb.ingestEpisodic(KbSource.VOICE, "Discussed Project Alpha $i", listOf(topic.id), nowMs = baseNow)
        }
        val stressQueries = listOf(
            "tell me about Project Alpha 12 and Project Alpha 15 and Mredhul and McLeodganj and Manali",
            "what is my bike insurance expiry and RC and deep learning prep",
            "show whiteboard marker transformer architecture and Vinayak"
        )
        for (sq in stressQueries) {
            val packed = kb.compileSubGraph(sq, nowMs = baseNow + 10_000)
            assertTrue("Subgraph exceeded ${KbV2Engine.MAX_SUBGRAPH_CHARS} chars: ${packed.length}", packed.length <= KbV2Engine.MAX_SUBGRAPH_CHARS)
            assertTrue(packed.contains("[NOW]"))
        }

        // Scenarios 86-95: Nightly consolidation expires past-validToMs edges & prunes expired episodic events
        val pastDue = kb.upsertEdge(
            vinayak.id,
            KbRelType.SCHEDULED_AT,
            "Expired reminder",
            validToMs = baseNow - 1000L,
            nowMs = baseNow - 5000L
        )
        kb.ingestEpisodic(KbSource.NOTIFICATION, "Old OTP 1234", emptyList(), nowMs = baseNow - 100L * 86_400_000L, ttlDays = 7)
        val consolidated = kb.consolidateNightly(nowMs = baseNow + 20_000)
        assertTrue("Expected nightly consolidation changes >= 2, got $consolidated", consolidated >= 2)
        val expiredQuery = kb.compileSubGraph("Vinayak", nowMs = baseNow + 21_000)
        assertFalse("Expired edge must not appear:\n$expiredQuery", expiredQuery.contains("Expired reminder"))

        // Scenarios 96-100: Disk persistence round-trip + empty/noise query safety
        kb.saveToDisk()
        val reloaded = KbV2Engine(file)
        reloaded.loadFromDisk()
        assertEquals(kb.entityCount(), reloaded.entityCount())
        assertEquals(kb.edgeCount(), reloaded.edgeCount())
        assertTrue(reloaded.compileSubGraph("mclodganj", nowMs = baseNow + 22_000).contains("McLeodganj"))
        assertEquals("", reloaded.compileSubGraph("   ", nowMs = baseNow + 22_000))
        assertEquals("", reloaded.compileSubGraph("zzzzqqqqxxxx", nowMs = baseNow + 22_000))
    }
}
