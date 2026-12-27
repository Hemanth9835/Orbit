package com.praxis.orbit.memory

import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class KbV2HemanthRecallTest {

    private fun buildSeededKb(): KbV2Engine {
        val kb = KbV2Engine(storageFile = null)
        val user = kb.upsertEntity(
            type = KbEntityType.PERSON,
            canonicalName = "Abdul Haq",
            aliases = setOf("me", "user", "Abdul")
        )
        val hemanth = kb.upsertEntity(
            type = KbEntityType.PERSON,
            canonicalName = "Hemanth",
            aliases = setOf(
                "Hemanth", "Hemant", "Hemanthh", "Heman",
                "teammate", "project teammate", "Orbit lead", "project partner"
            )
        )
        val dayMs = 86_400_000L
        val now = System.currentTimeMillis()
        kb.upsertEdge(
            srcId = hemanth.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Orbit project teammate handling core Android, Room, and backend integration (Day 1)",
            dstId = user.id,
            status = KbEdgeStatus.OPEN,
            nowMs = now - 29L * dayMs
        )
        kb.upsertEdge(
            srcId = hemanth.id,
            rel = KbRelType.PREFERS,
            dstLabel = "Agreed Git workflow rule: use feature branches and Pull Requests; never push directly to main (Day 1)",
            status = KbEdgeStatus.OPEN,
            nowMs = now - 28L * dayMs
        )
        kb.upsertEdge(
            srcId = hemanth.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Confirmed M5 milestone baseline has Room persistence, Calendar/Alarm adapters, and unit tests passing (Day 3)",
            status = KbEdgeStatus.DONE,
            nowMs = now - 26L * dayMs
        )
        kb.upsertEdge(
            srcId = hemanth.id,
            rel = KbRelType.SCHEDULED_AT,
            dstLabel = "Standup on 7 December completed: finalized JSON + JSONL dataset format in benchmarks/personas instead of Excel (Day 7)",
            status = KbEdgeStatus.DONE,
            nowMs = now - 22L * dayMs
        )
        kb.upsertEdge(
            srcId = hemanth.id,
            rel = KbRelType.RELATED_TO,
            dstLabel = "Flagged technical issue: high latency on budget 4 GB phones when prompts get too long (Day 10)",
            status = KbEdgeStatus.OPEN,
            nowMs = now - 19L * dayMs
        )
        kb.upsertEdge(
            srcId = hemanth.id,
            rel = KbRelType.DEPENDS_ON,
            dstLabel = "Suggested fix: lightweight SQLite GraphRAG using two simple SQLite tables keeping context under 80 tokens (Day 12)",
            status = KbEdgeStatus.OPEN,
            nowMs = now - 17L * dayMs
        )
        kb.upsertEdge(
            srcId = hemanth.id,
            rel = KbRelType.SCHEDULED_AT,
            dstLabel = "Internal MVP demo rehearsal on 29 December (moved from 27 December for mobile seeding tests) - completed (Day 29)",
            status = KbEdgeStatus.DONE,
            nowMs = now - 1L * dayMs
        )
        return kb
    }

    @Test
    fun gitRuleAndDatasetFormat_fastPathExact() {
        val kb = buildSeededKb()
        val reply = kb.answerDirectly("What git rules and datasets format did hemanth and I agree on")
        assertNotNull(reply)
        assertTrue(reply!!.contains("feature branches", ignoreCase = true))
        assertTrue(reply.contains("JSON + JSONL", ignoreCase = true))
    }

    @Test
    fun pluralRoleAliasAndTechIssue_fastPathExact() {
        val kb = buildSeededKb()
        val reply = kb.answerDirectly("what technical issue did my project teammates flag and what fix did he suggest")
        assertNotNull(reply)
        assertTrue(reply!!.contains("4 GB", ignoreCase = true))
        assertTrue(reply.contains("80 tokens", ignoreCase = true))
    }

    @Test
    fun rehearsalDateWithoutEntityNameAndTypo_fastPathExact() {
        val kb = buildSeededKb()
        val reply = kb.answerDirectly("what is the current internal demo rehersal date")
        assertNotNull(reply)
        assertTrue(reply!!.contains("29 December", ignoreCase = true))
    }

    @Test
    fun decoyAwsCloudPassword_returnsNull() {
        val kb = buildSeededKb()
        val reply = kb.answerDirectly("what cloud server password and AWS region does orbit use")
        assertNull("Decoy query must not match unrelated Git rule", reply)
    }

    @Test
    fun monthlySummary_fastPathReturnsMultipleEdges() {
        val kb = buildSeededKb()
        val reply = kb.answerDirectly("summarize my project progress with hemanth this month")
        assertNotNull(reply)
        assertTrue(reply!!.contains("29 December", ignoreCase = true))
        assertTrue(reply.contains("SQLite", ignoreCase = true))
    }

    @Test
    fun asrTypoAliasHeyman_resolvesMilestoneBaseline() {
        val kb = buildSeededKb()
        val reply = kb.answerDirectly("What did Heyman say about the MP milestone baseline?")
        assertNotNull(reply)
        assertTrue(reply!!.contains("M5 milestone baseline", ignoreCase = true))
        assertTrue(reply.contains("Room persistence", ignoreCase = true))
        assertTrue("Reply should not expose raw 'Day N' marker: $reply", !Regex("""\bDay\s+\d+\b""").containsMatchIn(reply))
    }

    @Test
    fun formatEdgeLabel_replacesDayNumbersWithNaturalDates() {
        val kb = KbV2Engine(storageFile = null)
        val dec26Ms = java.time.LocalDate.of(2026, 12, 26)
            .atStartOfDay(java.time.ZoneId.systemDefault())
            .toInstant().toEpochMilli()
        val edge = KbEdge(
            id = "t1",
            srcId = "p1",
            rel = KbRelType.RELATED_TO,
            dstLabel = "Borrowed electric kettle (Day 24) - returned Day 26",
            status = KbEdgeStatus.DONE,
            updatedAtMs = dec26Ms
        )
        val formatted = kb.formatEdgeLabelForHuman(edge, nowMs = dec26Ms)
        assertTrue("Expected natural date in: $formatted", formatted.contains("on Thursday"))
        assertTrue("Expected 'today' in: $formatted", formatted.contains("returned today"))
        assertTrue("Raw Day marker must be gone: $formatted", !formatted.contains("Day "))
    }
}
