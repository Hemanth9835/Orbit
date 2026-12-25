package com.praxis.orbit.memory

import com.praxis.orbit.data.MemoryEntryEntity
import com.praxis.orbit.data.SensitivityTier
import com.praxis.orbit.repository.KnowledgeVaultRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlin.math.sqrt

data class GroundedRetrievalResult(
    val matches: List<MemoryEntryEntity>,
    val isGrounded: Boolean
)

/**
 * Hybrid lexical (FTS4) + expanded token/synonym/trigram semantic retriever
 * across up to 500 active memories using Reciprocal Rank Fusion (RRF).
 * Runs off-main-thread and gates SECRET memories unless explicitly requested.
 */
class HybridMemoryRetriever(
    private val vaultRepository: KnowledgeVaultRepository,
    private val embedder: SemanticEmbedder = LocalSemanticEmbedder
) {

    private val synonymGroups: List<Set<String>> = listOf(
        setOf("rent", "lease", "landlord", "tenancy"),
        setOf("bill", "invoice", "receipt", "expense", "paid", "spent"),
        setOf("doctor", "hospital", "clinic", "medical", "health", "medicine"),
        setOf("flight", "ticket", "boarding", "airport", "travel"),
        setOf("pin", "password", "passcode", "secret", "netbanking", "upi"),
        setOf("exam", "test", "study", "syllabus", "chapter"),
        setOf("birthday", "bday", "anniversary", "gift")
    )

    suspend fun retrieve(
        query: String,
        limit: Int = 3,
        includeSecrets: Boolean = false
    ): GroundedRetrievalResult = withContext(Dispatchers.IO) {
        val cleaned = query.trim()
        if (cleaned.isBlank()) return@withContext GroundedRetrievalResult(emptyList(), isGrounded = false)

        val expandedTokens = expandQueryTokens(cleaned)
        val ftsQuery = LifeGraphRetriever.buildRelaxedFtsQuery(cleaned).ifBlank { cleaned }
        val ftsHits = vaultRepository.searchMemoryFts(ftsQuery, limit = 8)
            .filter { includeSecrets || !isSecret(it) }
        val recentPool = vaultRepository.activeMemories.first()
            .filter { includeSecrets || !isSecret(it) }
            .take(500)

        val queryVec = embedder.embed(cleaned).vectorInt8
        val semanticRanked = recentPool
            .map { entry ->
                val text = "${entry.subject} ${entry.content}"
                val entryVec = embedder.embed(text).vectorInt8
                val neuralScore = embedder.cosineSimilarity(queryVec, entryVec).coerceAtLeast(0.0)
                val tokScore = tokenOverlapScore(expandedTokens, tokenize(text))
                entry to (neuralScore * 0.70 + tokScore * 0.30)
            }
            .filter { it.second >= 0.18 }
            .sortedByDescending { it.second }
            .take(8)
            .map { it.first }

        // Reciprocal Rank Fusion (k = 60)
        val rrfScores = mutableMapOf<Long, Double>()
        val byId = mutableMapOf<Long, MemoryEntryEntity>()

        ftsHits.forEachIndexed { idx, item ->
            byId[item.id] = item
            rrfScores[item.id] = (rrfScores[item.id] ?: 0.0) + 1.0 / (60.0 + idx + 1)
        }
        semanticRanked.forEachIndexed { idx, item ->
            byId[item.id] = item
            rrfScores[item.id] = (rrfScores[item.id] ?: 0.0) + 1.0 / (60.0 + idx + 1)
        }

        val fused = rrfScores.entries
            .sortedByDescending { it.value }
            .take(limit)
            .mapNotNull { byId[it.key] }

        GroundedRetrievalResult(
            matches = fused,
            isGrounded = fused.isNotEmpty()
        )
    }

    private fun isSecret(entry: MemoryEntryEntity): Boolean =
        entry.category.equals("secret", ignoreCase = true) ||
            entry.sensitivityTier.equals(SensitivityTier.SECRET, ignoreCase = true)

    private fun tokenize(text: String): Set<String> =
        LocalSemanticEmbedder.tokenizeMeaningful(text).toSet()

    private fun expandQueryTokens(query: String): Set<String> {
        val base = tokenize(query).toMutableSet()
        for (group in synonymGroups) {
            if (base.any { it in group }) {
                base.addAll(group)
            }
        }
        return base
    }

    private fun tokenOverlapScore(queryTokens: Set<String>, docTokens: Set<String>): Double {
        if (queryTokens.isEmpty() || docTokens.isEmpty()) return 0.0
        val overlap = queryTokens.count { it in docTokens }.toDouble()
        return overlap / kotlin.math.min(queryTokens.size, docTokens.size).coerceAtLeast(1)
    }

    private fun trigramVector(text: String): Map<String, Double> {
        val norm = text.lowercase().replace(Regex("[^a-z0-9\\s]"), " ").trim()
        if (norm.length < 3) return emptyMap()
        val counts = mutableMapOf<String, Double>()
        for (i in 0..(norm.length - 3)) {
            val tri = norm.substring(i, i + 3)
            counts[tri] = (counts[tri] ?: 0.0) + 1.0
        }
        return counts
    }

    private fun cosineSimilarity(a: Map<String, Double>, b: Map<String, Double>): Double {
        if (a.isEmpty() || b.isEmpty()) return 0.0
        var dot = 0.0
        var normA = 0.0
        var normB = 0.0
        for ((k, v) in a) {
            normA += v * v
            b[k]?.let { dot += v * it }
        }
        for (v in b.values) normB += v * v
        val denom = sqrt(normA) * sqrt(normB)
        return if (denom == 0.0) 0.0 else dot / denom
    }
}
