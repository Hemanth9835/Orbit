package com.praxis.orbit.agents

import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.repository.BrainRepository
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Locale

data class PersonRecord(
    val id: String,
    val fullName: String,
    val relationshipTag: String,
    val birthdayMmDd: String?,
    val lastContactedEpochMs: Long?,
    val notes: String
)

/**
 * Brain v9 People & Relationships Specialist backed directly by `brain_entities` (`type = PERSON`).
 * Stores birthday, relationship tag, and contact cadence cleanly inside `attributesJson`.
 */
class PeopleAgent(private val brainDao: BrainDao) {

    private val repo = BrainRepository(brainDao)
    private val mmDdFormatter = DateTimeFormatter.ofPattern("MM-dd", Locale.ROOT)

    suspend fun savePersonDetails(
        fullName: String,
        birthdayMmDd: String? = null,
        relationshipTag: String = "friend",
        notes: String = "",
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val existing = repo.findPersonByName(fullName)
        val prevAttrs = existing?.let { parseJson(it.attributesJson) } ?: JSONObject()
        val attrs = JSONObject().apply {
            put("relationshipTag", relationshipTag.ifBlank { prevAttrs.optString("relationshipTag", "friend") })
            val bday = birthdayMmDd?.takeIf { it.isNotBlank() } ?: prevAttrs.optString("birthdayMmDd", "")
            put("birthdayMmDd", bday)
            put("lastContactedEpochMs", nowMs)
            put("checkInCadenceDays", prevAttrs.optInt("checkInCadenceDays", 90))
        }
        val mergedSummary = notes.trim().ifBlank { existing?.summary ?: "Relationship: $relationshipTag" }
        return repo.upsertEntityWithEmbedding(
            type = BrainEntityType.PERSON,
            title = fullName.trim(),
            summary = mergedSummary,
            attributesJson = attrs.toString(),
            emotionalValence = existing?.emotionalValence ?: 0.2f,
            importance = maxOf(existing?.importance ?: 0.75f, 0.75f),
            sensitivity = BrainSensitivity.PRIVATE,
            trustOrigin = TrustOrigin.USER_DIRECT,
            now = nowMs
        )
    }

    suspend fun recordInteractionOrGift(
        personName: String,
        interactionType: String,
        summary: String,
        occasion: String? = null,
        relationshipTag: String = "friend",
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val note = buildString {
            append("[$interactionType")
            if (!occasion.isNullOrBlank()) append(" • $occasion")
            append("] $summary")
        }
        val existing = repo.findPersonByName(personName)
        val combinedSummary = listOfNotNull(
            existing?.summary?.takeIf { it.isNotBlank() },
            note
        ).joinToString(" | ").take(320)

        return savePersonDetails(
            fullName = personName,
            relationshipTag = relationshipTag,
            notes = combinedSummary,
            nowMs = nowMs
        )
    }

    suspend fun recallPerson(nameQuery: String): String? {
        val matched = repo.findPersonByName(nameQuery) ?: return null
        val rec = matched.toPersonRecord()
        return buildString {
            append("${rec.fullName} (${rec.relationshipTag})")
            rec.birthdayMmDd?.takeIf { it.isNotBlank() }?.let { append(" • Birthday: $it") }
            if (rec.notes.isNotBlank()) append(" • Notes: ${rec.notes}")
        }
    }

    suspend fun getUpcomingBirthdays(
        today: LocalDate = LocalDate.now(),
        daysAhead: Int = 7
    ): List<PersonRecord> {
        val window = (0L..daysAhead.toLong()).map { today.plusDays(it).format(mmDdFormatter) }.toSet()
        return brainDao.getEntitiesByType(BrainEntityType.PERSON)
            .map { it.toPersonRecord() }
            .filter { !it.birthdayMmDd.isNullOrBlank() && it.birthdayMmDd in window }
    }

    suspend fun getNeglectedContacts(
        nowEpochMs: Long = System.currentTimeMillis(),
        cutoffDays: Long = 180L
    ): List<PersonRecord> {
        val cutoffMs = nowEpochMs - cutoffDays * 86_400_000L
        return brainDao.getEntitiesByType(BrainEntityType.PERSON)
            .map { it.toPersonRecord() }
            .filter { it.lastContactedEpochMs != null && it.lastContactedEpochMs > 0L && it.lastContactedEpochMs < cutoffMs }
    }

    private fun BrainEntity.toPersonRecord(): PersonRecord {
        val json = parseJson(attributesJson)
        val bday = json.optString("birthdayMmDd", "").takeIf { it.isNotBlank() }
        val lastContact = json.optLong("lastContactedEpochMs", 0L).takeIf { it > 0L }
        return PersonRecord(
            id = id,
            fullName = title,
            relationshipTag = json.optString("relationshipTag", "friend"),
            birthdayMmDd = bday,
            lastContactedEpochMs = lastContact,
            notes = summary
        )
    }

    private fun parseJson(raw: String): JSONObject =
        runCatching { JSONObject(raw) }.getOrDefault(JSONObject())
}
