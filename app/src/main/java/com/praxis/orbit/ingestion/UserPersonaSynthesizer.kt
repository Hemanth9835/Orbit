package com.praxis.orbit.ingestion

import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainRhythmCategory

/**
 * Brain v9 Persona Synthesizer backed directly by `user_rhythms` + `brain_entities`.
 * Zero raw-signal dump tables; distills inner circle and compact behavioral rhythms cleanly.
 */
object UserPersonaSynthesizer {

    suspend fun synthesize(
        brainDao: BrainDao,
        nowMs: Long = System.currentTimeMillis()
    ): Int {
        var updated = 0
        val people = brainDao.getEntitiesByType(BrainEntityType.PERSON).take(4)
        if (people.isNotEmpty()) {
            brainDao.upsertRhythm(
                key = "inner_circle",
                category = BrainRhythmCategory.PERSONA_STYLE,
                valueText = people.joinToString(", ") { it.title },
                numericHour = -1,
                now = nowMs
            )
            updated++
        }
        return updated
    }

    suspend fun buildCompactPersonaContext(brainDao: BrainDao): String {
        val rhythms = brainDao.getAllRhythms()
            .filterNot { it.key.startsWith("alias:") }
            .take(5)
        if (rhythms.isEmpty()) return ""
        return rhythms.joinToString("\n") { "- ${it.key}: ${it.valueText}" }
    }
}
