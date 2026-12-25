package com.praxis.orbit.perception

/**
 * Offline-first local document & OCR text normalizer for M10.
 * Cleans camera/OCR line breaks and extracts actionable lines for SLM or FTS5 memory.
 */
object OcrTextNormalizer {

    fun normalize(rawText: String): String {
        if (rawText.isBlank()) return ""
        return rawText
            .replace("\r\n", "\n")
            .lines()
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .joinToString("\n")
            .replace(Regex("[ \\t]{2,}"), " ")
    }

    fun extractActionableLines(normalizedText: String): List<String> {
        if (normalizedText.isBlank()) return emptyList()
        val keywords = listOf("exam", "test", "due", "deadline", "meeting", "alarm", "submit", "schedule")
        return normalizedText.lines().filter { line ->
            val lower = line.lowercase()
            keywords.any { lower.contains(it) }
        }
    }
}
