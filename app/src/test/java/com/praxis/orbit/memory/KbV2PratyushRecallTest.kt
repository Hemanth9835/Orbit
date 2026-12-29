package com.praxis.orbit.memory

import org.junit.Assert.assertTrue
import org.junit.Test

class KbV2PratyushRecallTest {

    private fun buildPratyushKb(): KbV2Engine {
        val kb = KbV2Engine(storageFile = null)
        val pratyush = kb.upsertEntity(
            type = KbEntityType.PERSON,
            canonicalName = "Pratyush",
            aliases = setOf(
                "Sg Pg Pratyush",
                "Pratyushal",
                "Prathush",
                "Pratyoosh",
                "Pratyus",
                "roommate",
                "hostel friend",
                "hostel roommate"
            )
        )
        val now = System.currentTimeMillis()
        kb.upsertEdge(
            srcId = pratyush.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Completed B.Tech in IT; working at a software company in Bangalore",
            status = KbEdgeStatus.OPEN,
            nowMs = now - 20L * 86_400_000L
        )
        kb.upsertEdge(
            srcId = pratyush.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Borrowed Type-C laptop charger (Day 2) - returned on Day 5",
            status = KbEdgeStatus.DONE,
            nowMs = now - 15L * 86_400_000L
        )
        kb.upsertEdge(
            srcId = pratyush.id,
            rel = KbRelType.OWNS_DOC,
            dstLabel = "Borrowed Abdul Haq's SQL notes notebook (Day 18) - STILL OPEN",
            status = KbEdgeStatus.OPEN,
            nowMs = now - 10L * 86_400_000L
        )
        kb.upsertEdge(
            srcId = pratyush.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Owes Abdul Haq 200 INR for cab fare (Day 21) - STILL OPEN",
            status = KbEdgeStatus.OPEN,
            nowMs = now - 8L * 86_400_000L
        )
        kb.upsertEdge(
            srcId = pratyush.id,
            rel = KbRelType.VISITED_AT,
            dstLabel = "Movie and burgers at PVR Koramangala (Day 13)",
            status = KbEdgeStatus.DONE,
            nowMs = now - 12L * 86_400_000L
        )
        return kb
    }

    @Test
    fun `open items match contact-corrected Sg Pg Pratyush query`() {
        val kb = buildPratyushKb()
        val sub = kb.compileSubGraph("What is still open between me and Sg Pg Pratyush?")
        assertTrue("Expected SQL notes in: $sub", sub.contains("SQL notes notebook"))
        assertTrue("Expected 200 INR in: $sub", sub.contains("200 INR"))
        assertTrue("Exceeded budget: ${sub.length}", sub.length <= KbV2Engine.MAX_SUBGRAPH_CHARS)
    }

    @Test
    fun `returned charger DONE edge is recalled without literal history keyword`() {
        val kb = buildPratyushKb()
        val sub = kb.compileSubGraph("Did Pratyush return my Type-C charger?")
        assertTrue("Expected returned charger in: $sub", sub.contains("Type-C laptop charger"))
    }

    @Test
    fun `older matching edge outranks newer unrelated edge`() {
        val kb = KbV2Engine(storageFile = null)
        val p = kb.upsertEntity(type = KbEntityType.PERSON, canonicalName = "Alex")
        val now = System.currentTimeMillis()
        kb.upsertEdge(
            srcId = p.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Borrowed Type-C laptop charger - returned",
            status = KbEdgeStatus.DONE,
            nowMs = now - 25L * 86_400_000L
        )
        kb.upsertEdge(
            srcId = p.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Borrowed electric kettle - returned",
            status = KbEdgeStatus.DONE,
            nowMs = now - 1L * 86_400_000L
        )
        val sub = kb.compileSubGraph("Did Alex return my type C charger?")
        assertTrue("Expected charger before kettle in: $sub", sub.indexOf("Type-C laptop charger") in 0 until sub.indexOf("electric kettle"))
    }

    @Test
    fun `hostel roommate alias resolves degree and work status`() {
        val kb = buildPratyushKb()
        val sub = kb.compileSubGraph("What branch did my hostel roommate graduate in?")
        assertTrue("Expected B.Tech in IT in: $sub", sub.contains("B.Tech in IT"))
    }

    @Test
    fun `hangout recall includes DONE VISITED_AT edge`() {
        val kb = buildPratyushKb()
        val sub = kb.compileSubGraph("Where did Pratyush and I hang out this month?")
        assertTrue("Expected PVR Koramangala in: $sub", sub.contains("PVR Koramangala"))
    }

    @Test
    fun `answerDirectly returns exact grounded memory and skips actions`() {
        val kb = KbV2Engine(storageFile = null)
        val sam = kb.upsertEntity(
            type = KbEntityType.PERSON,
            canonicalName = "Sam",
            aliases = setOf("roommate")
        )
        val now = System.currentTimeMillis()
        kb.upsertEdge(
            srcId = sam.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Borrowed electric kettle (Day 24) - returned Day 26",
            status = KbEdgeStatus.DONE,
            nowMs = now - 2L * 86_400_000L
        )
        kb.upsertEdge(
            srcId = sam.id,
            rel = KbRelType.OWNS_DOC,
            dstLabel = "Borrowed SQL notes notebook (Day 18) - STILL OPEN",
            status = KbEdgeStatus.OPEN,
            nowMs = now - 5L * 86_400_000L
        )
        kb.upsertEdge(
            srcId = sam.id,
            rel = KbRelType.VISITED_AT,
            dstLabel = "Sunday breakfast in HSR Layout (Day 6)",
            status = KbEdgeStatus.DONE,
            nowMs = now - 10L * 86_400_000L
        )

        val kettle = kb.answerDirectly("Did my roommate return my electric kettle?")
        assertTrue(
            "Expected electric kettle answer with natural date, got: $kettle",
            kettle != null && kettle.contains("electric kettle") && kettle.contains("returned") && !kettle.contains("Day 26")
        )

        val open = kb.answerDirectly("What is still open between me and Sam?")
        assertTrue("Expected open SQL notes answer, got: $open", open != null && open.contains("SQL notes notebook"))

        val hangout = kb.answerDirectly("Where did Sam and I hang out this month?")
        assertTrue("Expected hangout answer, got: $hangout", hangout != null && hangout.contains("HSR Layout"))

        val visit = kb.answerDirectly("Where did I visit with Sam this month?")
        assertTrue("Expected visit answer, got: $visit", visit != null && visit.contains("HSR Layout"))

        // Action / phone lookup queries must return null so tools handle them
        assertTrue("Phone lookup must not be hijacked", kb.answerDirectly("What is Sam's phone number and office address?") == null)
        assertTrue("Reminder must not be hijacked", kb.answerDirectly("Remind me to call Sam at 7 PM") == null)
    }
}
