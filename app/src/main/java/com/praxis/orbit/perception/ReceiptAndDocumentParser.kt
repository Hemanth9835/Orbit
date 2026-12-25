package com.praxis.orbit.perception

data class ExtractedReceipt(
    val merchant: String,
    val amountText: String?,
    val dateText: String?
)

/**
 * Offline structured extractor for receipts, bills, and financial notes in Phase 4.
 */
object ReceiptAndDocumentParser {

    // Supports thousands commas (e.g. ₹1,250.50 -> ₹1,250.50, fixing the 10x truncation bug!)
    private val amountRegex = Regex("""(?:₹|Rs\.?|INR|\$)\s*[\d,]+(?:\.\d{1,2})?""", RegexOption.IGNORE_CASE)
    private val totalLineCueRegex = Regex("""\b(?:grand\s+total|net\s+payable|amount\s+payable|total\s+amount|total)\b""", RegexOption.IGNORE_CASE)
    private val dateRegex = Regex(
        """\b(?:\d{4}-\d{2}-\d{2}|\d{1,2}[/-]\d{1,2}[/-]\d{2,4}|\d{1,2}\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*\s+\d{2,4})\b""",
        RegexOption.IGNORE_CASE
    )
    private val genericHeaderRegex = Regex("""^(?:tax\s+invoice|invoice|receipt|bill|gstin|date)\b""", RegexOption.IGNORE_CASE)

    fun parseReceipt(rawText: String): ExtractedReceipt {
        val normalized = OcrTextNormalizer.normalize(rawText)
        val lines = normalized.lines().map { it.trim() }.filter { it.isNotBlank() }
        val merchant = lines.firstOrNull { !genericHeaderRegex.containsMatchIn(it) }?.take(50)
            ?: lines.firstOrNull()?.take(50)
            ?: "Receipt"

        // Prefer amount on a Total / Grand Total line; fall back to first currency amount
        val totalLineAmount = lines.lastOrNull { totalLineCueRegex.containsMatchIn(it) }
            ?.let { amountRegex.find(it)?.value }
        val amount = totalLineAmount ?: amountRegex.find(normalized)?.value
        val date = dateRegex.find(normalized)?.value
        return ExtractedReceipt(
            merchant = merchant,
            amountText = amount,
            dateText = date
        )
    }
}
