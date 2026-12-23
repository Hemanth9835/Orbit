package com.praxis.orbit.personalization

import com.praxis.orbit.data.MemoryEntryEntity
import org.junit.Assert.assertTrue
import org.junit.Test

class MorningBriefingTest {

    @Test
    fun `builds concise briefing with memories and study hour`() {
        val memories = listOf(
            MemoryEntryEntity(1, "financial", "Expense", "Spent ₹450 on groceries", "auto_chat", 100L)
        )
        val briefing = MorningBriefingBuilder.build(memories, preferredStudyHour = 19)
        assertTrue(briefing.contains("1 saved memories"))
        assertTrue(briefing.contains("19:00"))
    }
}
