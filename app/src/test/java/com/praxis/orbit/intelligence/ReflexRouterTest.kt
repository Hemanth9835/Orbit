package com.praxis.orbit.intelligence

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflexRouterTest {

    @Test
    fun `routes combined greeting and schedule question in under 20ms`() {
        val startNs = System.nanoTime()
        val result = ReflexRouter.route("Hi, how are you? What's on my day today?")
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000L

        assertTrue("Expected ScheduleQuery, got $result", result is ReflexResult.ScheduleQuery)
        val query = result as ReflexResult.ScheduleQuery
        assertTrue(query.includesGreeting)
        assertEquals("today", query.targetDateLabel)
        assertTrue("ReflexRouter took ${elapsedMs}ms (expected < 20ms)", elapsedMs < 20L)
    }

    @Test
    fun `routes pure greeting instantly without SLM`() {
        val result = ReflexRouter.route("Hey!")
        assertTrue(result is ReflexResult.Greeting)
    }

    @Test
    fun `routes mid-conversation alarm time revision`() {
        val result = ReflexRouter.route("Actually make it 6:00 am instead")
        assertTrue("Expected TimeRevision, got $result", result is ReflexResult.TimeRevision)
        assertEquals("06:00", (result as ReflexResult.TimeRevision).newTime24h)
    }

    @Test
    fun `routes note recall query with extracted topic`() {
        val result = ReflexRouter.route("What did I write about the pitch deck?")
        assertTrue("Expected NoteQuery, got $result", result is ReflexResult.NoteQuery)
        assertEquals("the pitch deck", (result as ReflexResult.NoteQuery).queryTopic)
    }

    @Test
    fun `routes open-ended emotional conversation to SLM`() {
        val result = ReflexRouter.route("Honestly I'm exhausted and having a really rough day.")
        assertTrue(result is ReflexResult.OpenConversation)
    }
}
