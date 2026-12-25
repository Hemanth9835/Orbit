package com.praxis.orbit.perception

data class ExtractedDocumentResult(
    val fileName: String,
    val normalizedText: String,
    val actionableLines: List<String>,
    val charCount: Int
)

/**
 * Offline local document extractor for text, markdown, and CSV/notes.
 */
class DocumentPerceptionManager {

    fun extractFromText(fileName: String, rawContent: String): ExtractedDocumentResult {
        val normalized = OcrTextNormalizer.normalize(rawContent)
        val actionable = OcrTextNormalizer.extractActionableLines(normalized)
        return ExtractedDocumentResult(
            fileName = fileName,
            normalizedText = normalized,
            actionableLines = actionable,
            charCount = normalized.length
        )
    }
}
