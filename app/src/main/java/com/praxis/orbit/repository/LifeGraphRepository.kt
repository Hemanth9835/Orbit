package com.praxis.orbit.repository

import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.lifegraph.LifeGraphDao
import com.praxis.orbit.data.lifegraph.LifeGraphEdgeEntity
import com.praxis.orbit.data.lifegraph.LifeGraphEventEntity
import com.praxis.orbit.data.lifegraph.LifeGraphEventType
import com.praxis.orbit.data.lifegraph.LifeGraphNodeEntity
import com.praxis.orbit.data.lifegraph.LifeGraphSensitivity
import com.praxis.orbit.memory.KnowledgeMemoryManager
import com.praxis.orbit.memory.LocalSemanticEmbedder
import com.praxis.orbit.security.IngestionTrustBoundary
import kotlinx.coroutines.flow.Flow
import org.json.JSONObject
import java.util.Locale
import java.util.UUID

data class LifeGraphNeighborhood(
    val node: LifeGraphNodeEntity,
    val outgoingEdges: List<LifeGraphEdgeEntity>,
    val incomingEdges: List<LifeGraphEdgeEntity>,
    val neighbors: List<LifeGraphNodeEntity>,
    val recentEvents: List<LifeGraphEventEntity>
)

/**
 * Unified LifeGraph v2 Repository enforcing trust-boundary sanitization,
 * cascade-safe node upserts, sensitivity separation, and 1-hop graph expansion.
 */
class LifeGraphRepository(
    private val lifeGraphDao: LifeGraphDao
) {
    val activeNodes: Flow<List<LifeGraphNodeEntity>> = lifeGraphDao.observeActiveNodes()

    fun observeByType(type: String): Flow<List<LifeGraphNodeEntity>> =
        lifeGraphDao.observeActiveNodesByType(type)

    suspend fun upsertNode(
        type: String,
        title: String,
        summary: String,
        metadataJson: String = "{}",
        sensitivity: String = LifeGraphSensitivity.PRIVATE,
        trustOrigin: String = TrustOrigin.USER_DIRECT,
        importanceScore: Float = 0.5f,
        id: String = UUID.randomUUID().toString(),
        nowEpochMs: Long = System.currentTimeMillis()
    ): String {
        val safeTitle = IngestionTrustBoundary.sanitizeExternalContent(title, trustOrigin)
            .ifBlank { "Untitled" }
        val safeSummary = IngestionTrustBoundary.sanitizeExternalContent(summary, trustOrigin)
        val entity = LifeGraphNodeEntity(
            id = id,
            type = type,
            title = safeTitle,
            normalizedTitle = safeTitle.trim().lowercase(Locale.ROOT),
            summary = safeSummary,
            metadataJson = metadataJson,
            sensitivity = sensitivity,
            trustOrigin = trustOrigin,
            importanceScore = importanceScore.coerceIn(0f, 1f),
            createdAtEpochMs = nowEpochMs,
            updatedAtEpochMs = nowEpochMs
        )
        return lifeGraphDao.upsertNode(entity)
    }

    /**
     * Mem0 + Zep/Graphiti-inspired temporal entity resolution (`ADD / UPDATE / SUPERSEDE`):
     * - If `replacesQuery` matches active nodes of the same/similar subject, supersedes stale facts
     *   via `softDeleteNode` and records history in `metadataJson` + `STATUS_CHANGE` event.
     * - If an existing active node of the same `type` shares semantic similarity >= 0.86, updates it
     *   in place (preserving edges & ID) instead of spawning duplicate UUID fragments.
     */
    suspend fun upsertWithSemanticMerge(
        type: String,
        title: String,
        summary: String,
        replacesQuery: String = "",
        sensitivity: String = LifeGraphSensitivity.PRIVATE,
        trustOrigin: String = TrustOrigin.USER_DIRECT,
        importanceScore: Float = 0.65f,
        nowEpochMs: Long = System.currentTimeMillis()
    ): String {
        val safeTitle = IngestionTrustBoundary.sanitizeExternalContent(title, trustOrigin)
            .ifBlank { "Untitled" }
        val safeSummary = IngestionTrustBoundary.sanitizeExternalContent(summary, trustOrigin)
        val normTitle = safeTitle.trim().lowercase(Locale.ROOT)

        val candidates = if (sensitivity != LifeGraphSensitivity.SECRET) {
            runCatching { lifeGraphDao.getRecentNonSecretNodes(limit = 150) }.getOrDefault(emptyList())
        } else emptyList()

        val replaceTokens = replacesQuery.lowercase(Locale.ROOT)
            .split(Regex("""[\s,.;:!?]+"""))
            .filter { it.length >= 3 }
            .toSet()

        if (replaceTokens.isNotEmpty()) {
            candidates.filter { existing ->
                existing.normalizedTitle != normTitle &&
                    replaceTokens.any { tok ->
                        existing.normalizedTitle.contains(tok) ||
                            existing.summary.lowercase(Locale.ROOT).contains(tok)
                    }
            }.forEach { stale ->
                runCatching { lifeGraphDao.softDeleteNode(stale.id, nowEpochMs) }
            }
        }

        val queryEmb = LocalSemanticEmbedder.embed("$safeTitle $safeSummary $type").vectorInt8
        val matchedExisting = candidates.firstOrNull { it.normalizedTitle == normTitle && it.type.equals(type, ignoreCase = true) }
            ?: candidates
                .filter { it.type.equals(type, ignoreCase = true) }
                .maxByOrNull { existing ->
                    val existingEmb = LocalSemanticEmbedder.embed("${existing.title} ${existing.summary} ${existing.type}").vectorInt8
                    LocalSemanticEmbedder.cosineSimilarity(queryEmb, existingEmb)
                }?.takeIf { existing ->
                    val existingEmb = LocalSemanticEmbedder.embed("${existing.title} ${existing.summary} ${existing.type}").vectorInt8
                    LocalSemanticEmbedder.cosineSimilarity(queryEmb, existingEmb) >= 0.86
                }

        val metaJson = runCatching {
            val obj = matchedExisting?.metadataJson?.let { runCatching { JSONObject(it) }.getOrNull() } ?: JSONObject()
            if (matchedExisting != null && matchedExisting.summary != safeSummary) {
                obj.put("previousSummary", matchedExisting.summary.take(140))
                obj.put("previousUpdatedAt", matchedExisting.updatedAtEpochMs)
                obj.put("revisionCount", obj.optInt("revisionCount", 1) + 1)
            } else if (!obj.has("revisionCount")) {
                obj.put("revisionCount", 1)
            }
            if (replacesQuery.isNotBlank()) obj.put("supersededHint", replacesQuery.take(80))
            obj.toString()
        }.getOrDefault("{}")

        val targetId = matchedExisting?.id ?: UUID.randomUUID().toString()
        val finalId = upsertNode(
            type = type,
            title = safeTitle,
            summary = safeSummary,
            metadataJson = metaJson,
            sensitivity = sensitivity,
            trustOrigin = trustOrigin,
            importanceScore = maxOf(importanceScore, matchedExisting?.importanceScore ?: 0f),
            id = targetId,
            nowEpochMs = nowEpochMs
        )
        if (matchedExisting != null) {
            runCatching {
                recordEvent(
                    primaryNodeId = finalId,
                    eventType = LifeGraphEventType.STATUS_CHANGE,
                    payloadJson = JSONObject().put("updatedFrom", matchedExisting.summary.take(100)).toString(),
                    occurredAtEpochMs = nowEpochMs
                )
            }
        }
        return finalId
    }

    suspend fun linkNodes(
        sourceId: String,
        targetId: String,
        relation: String,
        weight: Float = 1.0f,
        nowEpochMs: Long = System.currentTimeMillis()
    ) {
        if (sourceId == targetId) return
        lifeGraphDao.insertEdgeIgnore(
            LifeGraphEdgeEntity(
                id = UUID.randomUUID().toString(),
                sourceId = sourceId,
                targetId = targetId,
                relation = relation,
                weight = weight.coerceIn(0.05f, 10f),
                createdAtEpochMs = nowEpochMs
            )
        )
    }

    suspend fun recordEvent(
        primaryNodeId: String,
        eventType: String,
        payloadJson: String = "{}",
        occurredAtEpochMs: Long = System.currentTimeMillis()
    ) {
        lifeGraphDao.insertEvent(
            LifeGraphEventEntity(
                id = UUID.randomUUID().toString(),
                primaryNodeId = primaryNodeId,
                eventType = eventType,
                payloadJson = payloadJson,
                occurredAtEpochMs = occurredAtEpochMs
            )
        )
    }

    suspend fun searchNonSecretFts(query: String, limit: Int = 10): List<LifeGraphNodeEntity> {
        val sanitized = KnowledgeMemoryManager.sanitizeFtsQuery(query)
        if (sanitized.isBlank()) return emptyList()
        return lifeGraphDao.searchNonSecretNodesFts(sanitized, limit)
    }

    suspend fun expandOneHopNeighbors(seedNodeIds: List<String>, limit: Int = 10): List<LifeGraphNodeEntity> {
        if (seedNodeIds.isEmpty()) return emptyList()
        return lifeGraphDao.getOneHopNeighborsNonSecret(seedNodeIds, limit)
    }

    suspend fun getNeighborhood(nodeId: String): LifeGraphNeighborhood? {
        val node = lifeGraphDao.getNodeById(nodeId) ?: return null
        return LifeGraphNeighborhood(
            node = node,
            outgoingEdges = lifeGraphDao.getEdgesFrom(nodeId),
            incomingEdges = lifeGraphDao.getEdgesTo(nodeId),
            neighbors = lifeGraphDao.getOneHopNeighborsNonSecret(listOf(nodeId), limit = 16),
            recentEvents = lifeGraphDao.getEventsForNode(nodeId, limit = 25)
        )
    }

    suspend fun softDelete(nodeId: String, nowEpochMs: Long = System.currentTimeMillis()) {
        lifeGraphDao.softDeleteNode(nodeId, nowEpochMs)
    }

    suspend fun restore(nodeId: String, nowEpochMs: Long = System.currentTimeMillis()) {
        lifeGraphDao.restoreNode(nodeId, nowEpochMs)
    }
}
