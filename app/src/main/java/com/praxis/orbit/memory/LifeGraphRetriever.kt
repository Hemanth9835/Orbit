package com.praxis.orbit.memory

import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainSensitivity
import java.util.Locale

data class RetrievedMemoryItem(
    val id: String,
    val title: String,
    val content: String,
    val category: String,
    val score: Double,
    val isSecret: Boolean,
    val emotionalValence: Float = 0.0f
)

data class LifeGraphRetrievalResult(
    val items: List<RetrievedMemoryItem>,
    val isGrounded: Boolean
) {
    fun formatForPrompt(): String {
        if (items.isEmpty()) return ""
        return items.joinToString("\n") { item ->
            val moodTag = when {
                item.emotionalValence <= -0.45f -> " (sensitive/stressful)"
                item.emotionalValence >= 0.50f -> " (positive/energizing)"
                else -> ""
            }
            "- [${item.category}$moodTag] ${item.title}: ${item.content}"
        }
    }
}

/**
 * Brain v9 3-Channel Spreading-Activation Retriever operating directly over `BrainDao`:
 * - Channel 1: SQLite FTS4 keyword search over `brain_entities_fts`
 * - Channel 2: 384-dim quantized INT8 semantic cosine similarity over `brain_embeddings`
 * - Channel 3: 1-hop graph neighborhood expansion over `brain_edges`
 * Strictly blocks SECRET entities unless `includeSecrets = true`.
 */
class LifeGraphRetriever(
    private val brainDao: BrainDao? = null
) {

    suspend fun retrieve(
        query: String,
        limit: Int = 5,
        includeSecrets: Boolean = false
    ): LifeGraphRetrievalResult {
        val dao = brainDao ?: return LifeGraphRetrievalResult(emptyList(), isGrounded = false)
        val cleaned = query.trim()
        if (cleaned.isBlank()) return LifeGraphRetrievalResult(emptyList(), isGrounded = false)

        val scored = linkedMapOf<String, RetrievedMemoryItem>()
        val ftsQuery = buildSafeFtsQuery(cleaned)

        // Channel 1: FTS4 lexical search
        val ftsHits = mutableListOf<BrainEntity>()
        if (ftsQuery.isNotBlank()) {
            ftsHits += runCatching { dao.searchNonSecretEntitiesFts(ftsQuery, limit = limit * 2) }
                .getOrDefault(emptyList())
            if (includeSecrets) {
                ftsHits += runCatching { dao.searchSecretEntitiesFts(ftsQuery, limit = 4) }
                    .getOrDefault(emptyList())
            }
        }
        ftsHits.forEachIndexed { idx, entity ->
            val rankScore = 0.85 - (idx * 0.05).coerceAtMost(0.45)
            mergeScore(scored, entity, rankScore)
        }

        // Channel 2: Quantized INT8 semantic cosine similarity (non-secret only)
        val queryEmb = LocalSemanticEmbedder.embed(cleaned)
        val embeddings = runCatching { dao.getActiveNonSecretEmbeddings() }.getOrDefault(emptyList())
        if (embeddings.isNotEmpty()) {
            val topVectorIds = embeddings
                .map { emb ->
                    val sim = LocalSemanticEmbedder.cosineSimilarity(
                        queryEmb.vectorInt8,
                        emb.vectorInt8
                    )
                    emb.entityId to sim
                }
                .filter { it.second >= 0.28 }
                .sortedByDescending { it.second }
                .take(limit * 2)

            for ((entityId, sim) in topVectorIds) {
                val entity = dao.getEntityById(entityId) ?: continue
                if (entity.deletedAt != null) continue
                if (entity.sensitivity == BrainSensitivity.SECRET && !includeSecrets) continue
                mergeScore(scored, entity, sim * 0.90)
            }
        }

        // Channel 3: 1-hop graph neighborhood expansion over brain_edges
        val seedIds = scored.keys.take(4)
        if (seedIds.isNotEmpty()) {
            val neighbors = runCatching { dao.getOneHopNeighborsNonSecret(seedIds, limit = limit) }
                .getOrDefault(emptyList())
            for (neighbor in neighbors) {
                mergeScore(scored, neighbor, 0.42 + neighbor.importance * 0.20)
            }
        }

        val ranked = scored.values
            .filter { includeSecrets || !it.isSecret }
            .sortedByDescending { it.score }
            .take(limit)

        return LifeGraphRetrievalResult(
            items = ranked,
            isGrounded = ranked.isNotEmpty()
        )
    }

    private fun mergeScore(
        map: MutableMap<String, RetrievedMemoryItem>,
        entity: BrainEntity,
        delta: Double
    ) {
        val isSecret = entity.sensitivity == BrainSensitivity.SECRET
        val existing = map[entity.id]
        val combined = if (existing == null) delta else maxOf(existing.score, delta) + 0.12
        map[entity.id] = RetrievedMemoryItem(
            id = entity.id,
            title = entity.title,
            content = entity.summary,
            category = entity.type.lowercase(Locale.ROOT),
            score = combined,
            isSecret = isSecret,
            emotionalValence = entity.emotionalValence
        )
    }

    companion object {
        private val stopWords = setOf(
            "the", "and", "for", "with", "what", "who", "when", "where", "how", "why",
            "about", "tell", "remember", "check", "find", "have", "does", "did", "was",
            "were", "are", "this", "that", "from", "your", "mine", "please", "orbit"
        )

        fun buildSafeFtsQuery(raw: String): String {
            val tokens = raw.lowercase(Locale.ROOT)
                .replace(Regex("""[^a-z0-9\s]"""), " ")
                .split(Regex("""\s+"""))
                .filter { it.length >= 2 && it !in stopWords }
                .distinct()
                .take(6)
            return tokens.joinToString(" OR ") { "$it*" }
        }

        fun buildRelaxedFtsQuery(raw: String): String = buildSafeFtsQuery(raw)

        /**
         * Gentle Ebbinghaus recency weighting:
         * - Fresh memories (<24h): boosted > 1.05x
         * - Active week (1–7 days): neutral 1.0x
         * - Older stale memories (>7 days): smooth exponential decay bounded to [0.55, 1.0]
         */
        fun computeRecencyDecayMultiplier(updatedAtMs: Long, nowMs: Long = System.currentTimeMillis()): Double {
            val ageMs = (nowMs - updatedAtMs).coerceAtLeast(0L)
            val ageDays = ageMs / 86_400_000.0
            return when {
                ageDays <= 1.0 -> 1.12 - (ageDays * 0.06)
                ageDays <= 7.0 -> 1.0
                else -> (0.55 + 0.45 * kotlin.math.exp(-(ageDays - 7.0) / 45.0)).coerceIn(0.55, 1.0)
            }
        }
    }
}
