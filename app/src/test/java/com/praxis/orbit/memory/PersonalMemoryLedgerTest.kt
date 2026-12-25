package com.praxis.orbit.memory

import com.praxis.orbit.call.OrbitCallScheduler
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.Calendar

class PersonalMemoryLedgerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `persists alarms, groceries, and friend call reminders across restarts`() {
        val file = tempFolder.newFile("orbit_ledger.json")
        val ledger1 = PersonalMemoryLedger(file)
        ledger1.recordCommitment("Alarm", "12:00 PM", "Noon alarm")
        ledger1.recordTurn("User", "At 6 I have to buy groceries for dinner")
        ledger1.recordCommitment("Reminder", "8:00 PM", "Call a friend")
        ledger1.flush()

        // Simulate app restart / switching from Living Orb to Call Orbit
        val ledger2 = PersonalMemoryLedger(file)
        val block = ledger2.formatCompactContextBlock()

        assertTrue("Expected 12:00 PM alarm in ledger:\n$block", block.contains("12:00 PM"))
        assertTrue("Expected groceries in ledger:\n$block", block.contains("groceries"))
        assertTrue("Expected 8:00 PM call a friend in ledger:\n$block", block.contains("Call a friend"))
    }

    @Test
    fun `ignores invalid hours like 35 hours and corrective meta-questions`() {
        val file = tempFolder.newFile("orbit_ledger_clean.json")
        val ledger = PersonalMemoryLedger(file)
        ledger.recordTurn("User", "You should proactively do 35 hours due to make a reminder.")
        ledger.recordTurn("User", "Tell me how will you remind me")
        ledger.recordTurn("User", "Set reminder at 8 pm to call Mredhul")

        val commitments = ledger.getCommitments()
        assertTrue("Expected no invalid '35' timeLabel: $commitments", commitments.none { it.timeLabel == "35" })
        assertTrue("Expected no meta-question reminder: $commitments", commitments.none { it.detail.contains("how will you") })
        assertTrue("Expected 8 PM commitment: $commitments", commitments.any { it.timeLabel.equals("8:00 PM", ignoreCase = true) || it.timeLabel.equals("8 PM", ignoreCase = true) })
    }

    @Test
    fun `extracts multi-clause by-time commitments from conversational sentence`() {
        val file = tempFolder.newFile("orbit_ledger_multi.json")
        val ledger = PersonalMemoryLedger(file)
        val specs = ledger.extractTimedCommitments(
            "By 2 I have a meeting with my teammates. By 6 I have to buy groceries. And by 8 I have to call my friend Mredhul.",
            nowHour24 = 13
        )
        assertTrue("Expected 3 commitments, got ${specs.size}: $specs", specs.size == 3)
        assertTrue("Expected 2:00 PM in $specs", specs.any { it.timeLabel == "2:00 PM" && it.hour24 == 14 })
        assertTrue("Expected 6:00 PM in $specs", specs.any { it.timeLabel == "6:00 PM" && it.hour24 == 18 })
        assertTrue("Expected 8:00 PM in $specs", specs.any { it.timeLabel == "8:00 PM" && it.hour24 == 20 })
    }

    @Test
    fun `replaces corrected contact reminder and prunes legacy junk details on load`() {
        val file = tempFolder.newFile("orbit_ledger_replace.json")
        file.writeText(
            """
            {
              "commitments": [
                {"kind":"Reminder","timeLabel":"8:00 PM","detail":"The part from that remind me to Bhavneet Sand"},
                {"kind":"Plan","timeLabel":"5:00 PM","detail":"No I don't need okay schedule an alarm then"}
              ],
              "turns": []
            }
            """.trimIndent()
        )
        val ledger = PersonalMemoryLedger(file)
        assertTrue("Expected junk entries pruned on load: ${ledger.getCommitments()}", ledger.getCommitments().isEmpty())

        ledger.recordCommitment("Reminder", "8:00 PM", "Insurance and RC papers for Bhavneet Sandhu", dateLabel = "Today")
        ledger.recordCommitment(
            kind = "Reminder",
            timeLabel = "8:00 PM",
            detail = "Insurance and RC papers for Vinayak",
            dateLabel = "Today",
            replacesQuery = "Bhavneet Sandhu"
        )
        val active = ledger.getCommitments()
        assertEquals(1, active.size)
        assertTrue(active.first().detail.contains("Vinayak"))
        assertFalse(active.any { it.detail.contains("Bhavneet") })
    }

    @Test
    fun `computeNextTriggerMillis respects explicit dayOffset=1 even early morning`() {
        val base = Calendar.getInstance().apply {
            set(2026, Calendar.DECEMBER, 19, 3, 25, 0)
            set(Calendar.MILLISECOND, 0)
        }.timeInMillis
        val triggerMs = OrbitCallScheduler.computeNextTriggerMillis(hour = 9, minute = 0, nowMillis = base, dayOffset = 1)
        val outCal = Calendar.getInstance().apply { timeInMillis = triggerMs }
        assertEquals(20, outCal.get(Calendar.DAY_OF_MONTH))
        assertEquals(9, outCal.get(Calendar.HOUR_OF_DAY))
        assertEquals(0, outCal.get(Calendar.MINUTE))
    }
}
