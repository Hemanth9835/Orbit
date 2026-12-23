package com.praxis.orbit

import com.praxis.orbit.data.ConversationDao
import com.praxis.orbit.data.ConversationMessageEntity
import com.praxis.orbit.data.ConversationSessionEntity
import com.praxis.orbit.data.PersonEntity
import com.praxis.orbit.data.PersonInteractionEntity
import com.praxis.orbit.data.UserPersonaTraitEntity
import com.praxis.orbit.intelligence.FakeGraphDao
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Phase 0 regression tests verifying cascade-safe DAO upserts and persona trait preservation.
 */
class Phase0HardeningTest {

    private class CascadeAwareFakeConversationDao : ConversationDao {
        val sessions = mutableMapOf<String, ConversationSessionEntity>()
        val messages = mutableListOf<ConversationMessageEntity>()
        var deleteCount = 0

        override suspend fun insertSessionIgnore(session: ConversationSessionEntity): Long {
            return if (sessions.containsKey(session.sessionId)) {
                -1L
            } else {
                sessions[session.sessionId] = session
                1L
            }
        }

        override suspend fun updateSession(session: ConversationSessionEntity): Int {
            return if (sessions.containsKey(session.sessionId)) {
                sessions[session.sessionId] = session
                1
            } else {
                0
            }
        }

        override suspend fun getSession(sessionId: String): ConversationSessionEntity? = sessions[sessionId]
        override fun observeSessions(): Flow<List<ConversationSessionEntity>> = flowOf(sessions.values.toList())

        override suspend fun insertMessage(message: ConversationMessageEntity): Long {
            val withId = message.copy(id = (messages.size + 1).toLong())
            messages += withId
            return withId.id
        }

        override suspend fun getRecentMessagesDesc(sessionId: String, limit: Int): List<ConversationMessageEntity> =
            messages.filter { it.sessionId == sessionId }.reversed().take(limit)

        override fun observeMessages(sessionId: String): Flow<List<ConversationMessageEntity>> =
            flowOf(messages.filter { it.sessionId == sessionId })

        override suspend fun clearSessionMessages(sessionId: String) {
            deleteCount++
            messages.removeAll { it.sessionId == sessionId }
        }
    }

    @Test
    fun `upsertPerson updates in place without wiping person_interactions`() = runTest {
        val dao = FakeGraphDao()
        val personId = dao.upsertPerson(
            PersonEntity(
                fullName = "Rahul",
                normalizedName = "rahul",
                relationshipTag = "friend",
                updatedAtEpochMs = 1000L
            )
        )
        dao.insertInteraction(
            PersonInteractionEntity(
                personId = personId,
                interactionType = "gift_given",
                summary = "Bought headphones",
                occurredAtEpochMs = 1000L,
                createdAtEpochMs = 1000L
            )
        )

        val updatedId = dao.upsertPerson(
            PersonEntity(
                id = personId,
                fullName = "Rahul",
                normalizedName = "rahul",
                relationshipTag = "family",
                notes = "Updated note",
                updatedAtEpochMs = 2000L
            )
        )

        assertEquals(personId, updatedId)
        assertEquals(1, dao.getAllPeople().size)
        assertEquals("family", dao.getAllPeople().first().relationshipTag)
        assertEquals(1, dao.getInteractionsForPerson(personId).size)
    }

    @Test
    fun `upsertPersonaTrait preserves primary key and accumulates evidenceCount`() = runTest {
        val dao = FakeGraphDao()
        val firstId = dao.upsertPersonaTrait(
            UserPersonaTraitEntity(
                traitKey = "top_spend_category",
                traitValue = "groceries",
                confidence = 0.7f,
                evidenceCount = 1,
                updatedAtEpochMs = 1000L
            )
        )
        val secondId = dao.upsertPersonaTrait(
            UserPersonaTraitEntity(
                traitKey = "top_spend_category",
                traitValue = "dining",
                confidence = 0.85f,
                evidenceCount = 1,
                updatedAtEpochMs = 2000L
            )
        )

        assertEquals(firstId, secondId)
        val trait = dao.findPersonaTraitByKey("top_spend_category")!!
        assertEquals("dining", trait.traitValue)
        assertTrue(trait.evidenceCount >= 2)
    }

    @Test
    fun `upsertSession updates existing session in place without clearing messages`() = runTest {
        val dao = CascadeAwareFakeConversationDao()
        dao.upsertSession(
            ConversationSessionEntity(
                sessionId = "default-session",
                title = "Initial",
                createdAtEpochMs = 1000L,
                updatedAtEpochMs = 1000L
            )
        )
        dao.insertMessage(
            ConversationMessageEntity(
                sessionId = "default-session",
                role = "user",
                content = "Hello Orbit",
                timestampEpochMs = 1001L
            )
        )

        dao.upsertSession(
            ConversationSessionEntity(
                sessionId = "default-session",
                title = "Updated Title",
                createdAtEpochMs = 1000L,
                updatedAtEpochMs = 2000L
            )
        )

        assertEquals("Updated Title", dao.getSession("default-session")?.title)
        assertEquals(0, dao.deleteCount)
        assertEquals(1, dao.getRecentMessagesDesc("default-session", 10).size)
    }
}
