package com.praxis.orbit.intelligence

import com.praxis.orbit.data.ConversationMessageEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ContextManagerTest {

    private val contextManager = ContextManager(maxTurns = 4, maxContextChars = 200)

    @Test
    fun `detects short follow-up phrases`() {
        assertTrue(contextManager.isLikelyFollowUp("make it 7 PM"))
        assertTrue(contextManager.isLikelyFollowUp("for 45 minutes"))
        assertFalse(contextManager.isLikelyFollowUp("Schedule dentist on 12 December at 15:00"))
    }

    @Test
    fun `resolves follow-up against last user turn`() {
        val recentDesc = listOf(
            ConversationMessageEntity(
                id = 2,
                sessionId = "s1",
                role = "assistant",
                content = "Intent: SET_REMINDER, tasks: 1",
                timestampEpochMs = 200L
            ),
            ConversationMessageEntity(
                id = 1,
                sessionId = "s1",
                role = "user",
                content = "Set an alarm for 6 PM today",
                timestampEpochMs = 100L
            )
        )

        val resolved = contextManager.resolveInputWithContext("make it 7 PM", recentDesc)
        assertEquals("Set an alarm for 6 PM today (make it 7 PM)", resolved)
    }

    @Test
    fun `formats bounded history within char limit`() {
        val recentDesc = (1..6).map { idx ->
            ConversationMessageEntity(
                id = idx.toLong(),
                sessionId = "s1",
                role = if (idx % 2 == 1) "user" else "assistant",
                content = "Turn $idx message",
                timestampEpochMs = idx * 100L
            )
        }.reversed()

        val formatted = contextManager.formatBoundedHistory(recentDesc)
        assertTrue(formatted.length <= 200)
        assertTrue(formatted.contains("Turn 6 message"))
    }
}
