package com.praxis.orbit.intelligence

import com.praxis.orbit.memory.LocalSemanticEmbedder
import com.praxis.orbit.memory.QuantizedEmbedding
import com.praxis.orbit.retrieval.PhoneQueryKind
import java.util.Locale

enum class SemanticFastIntent {
    NOTIFICATIONS,
    MISSED_CALLS,
    EXPENSES,
    CHAT_OR_SCHEDULE
}

/**
 * MiniLM Vector Semantic Intent Router (Chapter 2):
 * Runs in < 2 ms using cached 384-dim INT8 embeddings from [LocalSemanticEmbedder]
 * when MiniLM (`modelVersion >= 2`) is active, catching natural conversational paraphrases
 * of read-only phone queries without fragile regex maintenance.
 */
object SemanticIntentRouter {

    private val COMPLEX_OR_SCHEDULE_GUARD = Regex(
        """\b(?:remind(?:er)?|alarm|schedule|tomorrow|not\s+|instead|why|how\s+will|explain|your\s+morning|your\s+evening|brief\s+for\s+me)\b|\b(?:at|by|for)\s+\d""",
        RegexOption.IGNORE_CASE
    )

    private val ANCHORS: List<Pair<SemanticFastIntent, String>> = listOf(
        SemanticFastIntent.NOTIFICATIONS to "check my unread whatsapp messages emails and phone notifications",
        SemanticFastIntent.MISSED_CALLS to "did anyone call me earlier or are there any missed phone calls",
        SemanticFastIntent.EXPENSES to "how much money did I spend recently and any unpaid bills due",
        SemanticFastIntent.CHAT_OR_SCHEDULE to "set an alarm remind me tomorrow call my friend or talk about plans"
    )

    @Volatile
    private var cachedVersion: Int = -1

    @Volatile
    private var anchorVecs: List<Pair<SemanticFastIntent, QuantizedEmbedding>> = emptyList()

    internal fun warmUp() {
        if (LocalSemanticEmbedder.isNeuralActive()) ensureAnchors()
    }

    private fun ensureAnchors(): List<Pair<SemanticFastIntent, QuantizedEmbedding>> {
        val ver = LocalSemanticEmbedder.modelVersion
        if (ver == cachedVersion && anchorVecs.isNotEmpty()) return anchorVecs
        val built = ANCHORS.map { (intent, phrase) -> intent to LocalSemanticEmbedder.embed(phrase) }
        anchorVecs = built
        cachedVersion = ver
        return built
    }

    fun classifyFastPhoneQueryOrNull(utterance: String): PhoneQueryKind? {
        val trimmed = utterance.trim()
        if (trimmed.length < 8 || COMPLEX_OR_SCHEDULE_GUARD.containsMatchIn(trimmed)) return null
        if (!LocalSemanticEmbedder.isNeuralActive()) return null

        val queryVec = LocalSemanticEmbedder.embed(trimmed)
        val anchors = ensureAnchors()
        var bestIntent = SemanticFastIntent.CHAT_OR_SCHEDULE
        var bestScore = -1.0
        var chatScore = 0.0

        for ((intent, anchorVec) in anchors) {
            val sim = LocalSemanticEmbedder.cosineSimilarity(queryVec.vectorInt8, anchorVec.vectorInt8)
            if (intent == SemanticFastIntent.CHAT_OR_SCHEDULE) {
                chatScore = sim
            }
            if (sim > bestScore) {
                bestScore = sim
                bestIntent = intent
            }
        }

        if (bestIntent == SemanticFastIntent.CHAT_OR_SCHEDULE) return null
        if (bestScore < 0.70 || (bestScore - chatScore) < 0.07) return null

        return when (bestIntent) {
            SemanticFastIntent.NOTIFICATIONS -> PhoneQueryKind.NOTIFICATIONS
            SemanticFastIntent.MISSED_CALLS -> PhoneQueryKind.MISSED_CALLS
            SemanticFastIntent.EXPENSES -> PhoneQueryKind.EXPENSES_AND_BILLS
            SemanticFastIntent.CHAT_OR_SCHEDULE -> null
        }
    }
}
