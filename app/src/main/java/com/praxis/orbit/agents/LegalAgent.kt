package com.praxis.orbit.agents

import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainCommitment
import com.praxis.orbit.data.brain.BrainCommitmentKind
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.repository.BrainRepository
import org.json.JSONObject

data class DocumentDeadlineRecord(
    val entityId: String,
    val title: String,
    val docType: String,
    val expiryOrDueDateIso: String?,
    val summary: String
)

/**
 * Brain v9 Document & Deadline Specialist backed by unified `brain_entities` (`DOCUMENT`)
 * and automatically linked to `commitments` (`DEADLINE`) when an expiry date is present.
 */
class LegalAgent(private val brainDao: BrainDao) {

    private val repo = BrainRepository(brainDao)

    suspend fun recordObligation(
        title: String,
        docType: String,
        advocateOrCounterparty: String? = null,
        expiryOrDueDateIso: String? = null,
        summary: String,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        val attrs = JSONObject().apply {
            put("docType", docType)
            put("advocateOrCounterparty", advocateOrCounterparty.orEmpty())
            put("expiryOrDueDateIso", expiryOrDueDateIso.orEmpty())
            put("status", "ACTIVE")
        }
        val entityId = repo.upsertEntityWithEmbedding(
            type = BrainEntityType.DOCUMENT,
            title = title.trim(),
            summary = summary.trim(),
            attributesJson = attrs.toString(),
            importance = 0.78f,
            sensitivity = BrainSensitivity.PRIVATE,
            trustOrigin = TrustOrigin.USER_DIRECT,
            now = nowMs
        )
        if (!expiryOrDueDateIso.isNullOrBlank()) {
            brainDao.insertCommitment(
                BrainCommitment(
                    entityId = entityId,
                    title = title.trim(),
                    normalizedTitle = BrainRepository.normalizeKey(title),
                    kind = BrainCommitmentKind.DEADLINE,
                    dueDateIso = expiryOrDueDateIso,
                    status = "PENDING",
                    createdAt = nowMs,
                    updatedAt = nowMs
                )
            )
        }
        return entityId
    }

    suspend fun getActiveObligations(): List<DocumentDeadlineRecord> {
        return brainDao.getEntitiesByType(BrainEntityType.DOCUMENT)
            .map { it.toRecord() }
    }

    private fun BrainEntity.toRecord(): DocumentDeadlineRecord {
        val json = runCatching { JSONObject(attributesJson) }.getOrDefault(JSONObject())
        return DocumentDeadlineRecord(
            entityId = id,
            title = title,
            docType = json.optString("docType", "document"),
            expiryOrDueDateIso = json.optString("expiryOrDueDateIso", "").takeIf { it.isNotBlank() },
            summary = summary
        )
    }
}
