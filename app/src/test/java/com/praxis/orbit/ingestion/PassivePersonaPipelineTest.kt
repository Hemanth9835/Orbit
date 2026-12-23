package com.praxis.orbit.ingestion

import com.praxis.orbit.FakeBrainDao
import com.praxis.orbit.agents.PeopleAgent
import com.praxis.orbit.data.brain.BrainRhythmCategory
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PassivePersonaPipelineTest {

    @Test
    fun `UserPersonaSynthesizer distills inner circle and rhythms into compact context`() = runTest {
        val dao = FakeBrainDao()
        val now = 1_700_000_000_000L

        dao.upsertRhythm("wake_hour", BrainRhythmCategory.TIME_ANCHOR, "7:00", numericHour = 7, now = now)
        PeopleAgent(dao).savePersonDetails(fullName = "Rahul", relationshipTag = "friend", nowMs = now)

        val updated = UserPersonaSynthesizer.synthesize(dao, nowMs = now)
        assertEquals(1, updated)

        val context = UserPersonaSynthesizer.buildCompactPersonaContext(dao)
        assertTrue(context.contains("wake_hour: 7:00"))
        assertTrue(context.contains("inner_circle: Rahul"))
        assertTrue(context.length < 300)
    }
}
