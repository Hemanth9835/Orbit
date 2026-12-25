package com.praxis.orbit

import com.praxis.orbit.companion.CounterfactualNightWorker
import com.praxis.orbit.memory.PersonalMemoryLedger
import com.praxis.orbit.voice.StreamingTtsBuffer
import com.praxis.orbit.voice.TextToSpeechController
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.ZoneId
import java.time.ZonedDateTime

class Chapter4EndToEndTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `StreamingTtsBuffer never splits on abbreviations or decimal numbers`() {
        val spoken = mutableListOf<String>()
        val buffer = StreamingTtsBuffer { sentence -> spoken += sentence }
        val stream = "Meet Dr. Sharma at 8.30 a.m. in Pune. Bring the invoice."
        stream.chunked(4).forEach { chunk -> buffer.appendToken(chunk) }
        buffer.flushRemaining()

        assertEquals(2, spoken.size)
        assertEquals("Meet Dr. Sharma at 8.30 a.m. in Pune.", spoken[0])
        assertEquals("Bring the invoice.", spoken[1])
    }

    @Test
    fun `TextToSpeechController splitIntoSpokenSentences preserves Rs Mr p_m and decimals`() {
        val sentences = TextToSpeechController.splitIntoSpokenSentences(
            "Pay Rs. 450.50 to Mr. Nair by 6.15 p.m. today. Done!"
        )
        assertEquals(2, sentences.size)
        assertEquals("Pay Rs. 450.50 to Mr. Nair by 6.15 p.m. today.", sentences[0])
        assertEquals("Done!", sentences[1])
    }

    @Test
    fun `Night Librarian window supports overnight plus morning catchup once per day and aligns 02_30 delay`() {
        assertTrue(CounterfactualNightWorker.shouldRunInWindow(hour24 = 2, todayIso = "2026-12-19", lastRunDate = null))
        assertTrue(CounterfactualNightWorker.shouldRunInWindow(hour24 = 8, todayIso = "2026-12-19", lastRunDate = "2026-12-18"))
        assertFalse(CounterfactualNightWorker.shouldRunInWindow(hour24 = 8, todayIso = "2026-12-19", lastRunDate = "2026-12-19"))
        assertFalse(CounterfactualNightWorker.shouldRunInWindow(hour24 = 15, todayIso = "2026-12-19", lastRunDate = null))

        val zone = ZoneId.of("UTC")
        val beforeSlot = ZonedDateTime.of(2026, 12, 19, 1, 0, 0, 0, zone)
        assertEquals(90L * 60_000L, CounterfactualNightWorker.computeDelayToNextOvernightSlotMs(beforeSlot))

        val afterSlot = ZonedDateTime.of(2026, 12, 19, 3, 0, 0, 0, zone)
        assertEquals(23L * 3_600_000L + 30L * 60_000L, CounterfactualNightWorker.computeDelayToNextOvernightSlotMs(afterSlot))
    }

    @Test
    fun `Night Librarian merges proactive briefing alerts into morning reflection`() {
        val alert = "You have 1 upcoming birthday(s), 2 pending bill(s)."
        val reflection = CounterfactualNightWorker.buildMorningReflection(
            summaries = emptyList(),
            postponements = emptyList(),
            dueDecisions = emptyList(),
            proactiveSummary = alert
        )
        assertTrue(reflection.contains("1 upcoming birthday(s)"))
        assertTrue(reflection.contains("2 pending bill(s)"))
    }

    @Test
    fun `PersonalMemoryLedger prunes expired day items while promoting yesterday Tomorrow plans and keeping notes`() {
        val file = tempFolder.newFile("ledger_c4.json")
        val zone = ZoneId.of("UTC")
        val todayNoonMs = ZonedDateTime.of(2026, 12, 19, 12, 0, 0, 0, zone).toInstant().toEpochMilli()
        val yesterdayMorningMs = ZonedDateTime.of(2026, 12, 18, 8, 0, 0, 0, zone).toInstant().toEpochMilli()

        file.writeText(
            """
            {
              "commitments": [
                {"kind":"Note","timeLabel":"","detail":"Passport in top drawer","createdAtMs":$yesterdayMorningMs},
                {"kind":"Reminder","timeLabel":"8:00 AM","detail":"Call Rahul","createdAtMs":$yesterdayMorningMs,"dateLabel":"Today"},
                {"kind":"Calendar","timeLabel":"10:00 AM","detail":"Dentist visit","createdAtMs":$yesterdayMorningMs,"dateLabel":"Tomorrow"}
              ],
              "turns": []
            }
            """.trimIndent()
        )

        val ledger = PersonalMemoryLedger(file, eagerLoad = true)
        val removed = ledger.pruneExpiredBeforeToday(nowMs = todayNoonMs, maxAgeHours = 24L, zoneId = zone)
        ledger.flush()

        assertEquals(1, removed)
        val remaining = ledger.getCommitments()
        assertEquals(2, remaining.size)
        assertTrue(remaining.any { it.kind == "Note" && it.detail == "Passport in top drawer" })
        val promoted = remaining.first { it.kind == "Calendar" }
        assertEquals("Dentist visit", promoted.detail)
        assertEquals("Today", promoted.dateLabel)
    }
}
