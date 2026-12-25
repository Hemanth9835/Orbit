package com.praxis.orbit.intelligence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ConversationalPromptFixTest {

    @Test
    fun `sanitizeConversationalOutput strips think tags and leaked User turns`() {
        val raw = "<think>User asked about Rahul. Let me check context.</think>\nOrbit: You have coffee with Rahul at 3 PM.\nUser: Thanks!\nOrbit: Anytime!"
        val cleaned = PromptTemplateManager.sanitizeConversationalOutput(raw)
        assertEquals("You have coffee with Rahul at 3 PM.", cleaned)
        assertFalse(cleaned.contains("<think>"))
        assertFalse(cleaned.contains("User:"))
    }

    @Test
    fun `sanitizeConversationalOutput handles unclosed think block`() {
        val raw = "Sure, I saved that.<think>still reasoning when maxTokens hit"
        assertEquals("Sure, I saved that.", PromptTemplateManager.sanitizeConversationalOutput(raw))
    }

    @Test
    fun `conversational prompt injects live time, vault memory, and bounded chat history`() {
        val prompt = PromptTemplateManager.buildConversationalPrompt(
            userInput = "What did we decide about Rahul?",
            memoryContext = "- [people] Rahul: Prefers filter coffee",
            conversationHistory = "user: Meet Rahul tomorrow\nassistant: Got it, tomorrow at 3 PM.",
            currentDateTimeText = "Thursday, 2026-12-10 15:05",
            disableThinkingTag = true
        )
        assertTrue(prompt.contains("What did we decide about Rahul? /no_think"))
        assertTrue(prompt.contains("Current Date & Time: Thursday, 2026-12-10 15:05"))
        assertTrue(prompt.contains("Private Personal Context:"))
        assertTrue(prompt.contains("Recent Conversation:"))
        assertTrue(prompt.contains("Meet Rahul tomorrow"))
        assertTrue(prompt.contains("User: What did we decide about Rahul?"))
    }

    @Test
    fun `conversational system prompt defines Orbit Chief-of-Staff persona`() {
        val systemPrompt = PromptTemplateManager.buildConversationalSystemPrompt(disableThinkingTag = true)
        assertTrue(systemPrompt.startsWith("/no_think"))
        assertTrue(systemPrompt.contains("Chief-of-Staff"))
    }
}
