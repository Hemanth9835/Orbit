package com.praxis.orbit.memory

data class ExtractedMemoryFact(
    val category: String,
    val subject: String,
    val content: String
)

/**
 * Automatic memory extractor backed by [MemoryWriteGate].
 * Enforces strict question rejection and word-boundary classification so queries
 * never self-poison the vault or bypass the Faithfulness Gate.
 */
object AutoMemoryExtractor {

    fun extractOrNull(userInput: String): ExtractedMemoryFact? {
        val candidate = MemoryWriteGate.evaluate(userInput) ?: return null
        return ExtractedMemoryFact(
            category = candidate.category,
            subject = candidate.subject,
            content = candidate.content
        )
    }
}
