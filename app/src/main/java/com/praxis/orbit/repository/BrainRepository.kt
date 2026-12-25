package com.praxis.orbit.repository

import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEmbedding
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.memory.LocalSemanticEmbedder
import kotlinx.coroutines.flow.Flow
import java.util.Locale
import java.util.UUID

/**
 * Single clean repository over ORBIT Brain v9's 9-table cognitive database.
 * Handles entity upserts with automatic INT8 semantic embeddings, soft-delete 1-tap Undo,
 * and cascade-safe edge reinforcement.
 */
class BrainRepository(private val brainDao: BrainDao) {

    fun observeActiveEntities(): Flow<List<BrainEntity>> = brainDao.observeActiveEntities()

    fun observeEntitiesByType(type: String): Flow<List<BrainEntity>> = brainDao.observeEntitiesByType(type)

    suspend fun upsertEntityWithEmbedding(
        type: String,
        title: String,
        summary: String,
        attributesJson: String = "{}",
        emotionalValence: Float = 0.0f,
        importance: Float = 0.5f,
        sensitivity: String = BrainSensitivity.PRIVATE,
        trustOrigin: String = TrustOrigin.USER_DIRECT,
        now: Long = System.currentTimeMillis()
    ): String {
        val cleanTitle = title.trim().ifBlank { "Untitled" }
        val normalized = normalizeKey(cleanTitle)
        val entity = BrainEntity(
            id = UUID.randomUUID().toString(),
            type = type,
            title = cleanTitle,
            normalizedTitle = normalized,
            summary = summary.trim(),
            attributesJson = attributesJson,
            emotionalValence = emotionalValence.coerceIn(-1f, 1f),
            importance = importance.coerceIn(0f, 1f),
            sensitivity = sensitivity,
            trustOrigin = trustOrigin,
            lastAccessedAt = now,
            createdAt = now,
            updatedAt = now
        )
        val savedId = brainDao.upsertEntityCascadeSafe(entity)

        // Generate 384-dim quantized INT8 semantic embedding for non-secret entities
        if (sensitivity != BrainSensitivity.SECRET) {
            val emb = LocalSemanticEmbedder.embed("$cleanTitle $summary")
            brainDao.upsertEmbedding(
                BrainEmbedding(
                    entityId = savedId,
                    vectorInt8 = emb.vectorInt8,
                    normScale = emb.normScale,
                    modelVersion = emb.modelVersion,
                    updatedAt = now
                )
            )
        }
        return savedId
    }

    suspend fun linkEntities(
        sourceId: String,
        targetId: String,
        relation: String,
        emotionalValence: Float = 0.0f,
        weightStep: Float = 0.15f,
        now: Long = System.currentTimeMillis()
    ): String? {
        if (sourceId == targetId) return null
        return brainDao.reinforceEdge(
            sourceId = sourceId,
            targetId = targetId,
            relation = relation,
            emotionalValence = emotionalValence,
            weightStep = weightStep,
            now = now
        )
    }

    suspend fun softDelete(entityId: String, now: Long = System.currentTimeMillis()) {
        brainDao.softDeleteEntity(entityId, now)
    }

    suspend fun restore(entityId: String, now: Long = System.currentTimeMillis()) {
        brainDao.restoreEntity(entityId, now)
    }

    suspend fun findPersonByName(query: String): BrainEntity? {
        val norm = normalizeKey(query)
        val exact = brainDao.findActiveEntity(norm, BrainEntityType.PERSON)
        if (exact != null) return exact
        return brainDao.getEntitiesByType(BrainEntityType.PERSON).firstOrNull { p ->
            p.normalizedTitle.contains(norm) || norm.contains(p.normalizedTitle)
        }
    }

    companion object {
        fun normalizeKey(raw: String): String =
            raw.trim().lowercase(Locale.ROOT).replace(Regex("""\s+"""), " ")
    }
}
