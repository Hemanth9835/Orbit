package com.praxis.orbit.agents

import com.praxis.orbit.data.KnowledgeGraphDao
import com.praxis.orbit.repository.KnowledgeVaultRepository

data class FinanceSummary(
    val totalExpensesMinorUnits: Long,
    val unpaidBillsCount: Int
) {
    val totalExpensesFormatted: String
        get() = "₹%.2f".format(totalExpensesMinorUnits / 100.0)
}

/**
 * Phase C Specialist Agent: Finance, Expenses, Bills & CA Tax Tracking.
 * Supports both currency-prefixed amounts ("₹850", "$20") and natural verb-anchored numbers
 * ("paid 500 for Uber", "owe CA 5k"). Uses integer minor units (paise/cents) to avoid float drift.
 */
class FinanceCAAgent(
    private val vaultRepository: KnowledgeVaultRepository,
    private val graphDao: KnowledgeGraphDao
) {
    private val compactKRegex = Regex("""(?:₹|Rs\.?|INR|\$|\bpaid\b|\bspent\b|\bowe\b|\bdue\b|\bbill\b)\s*(?:[A-Za-z]+\s+){0,2}?(\d+(?:\.\d+)?)\s*k\b""", RegexOption.IGNORE_CASE)
    private val currencyAmountRegex = Regex("""(?:₹|Rs\.?|INR|\$)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val verbAmountRegex = Regex(
        """\b(?:paid|spent|owe|owed|due|bill|charged|cost)\s+(?:[A-Za-z]+\s+){0,3}?([\d,]+(?:\.\d{1,2})?)\b(?!\s*(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec|january|february|march|april|june|july|august|september|october|november|december|am|pm|a\.m\.|p\.m\.))""",
        RegexOption.IGNORE_CASE
    )

    fun parseAmountMinorUnits(rawText: String): Long? {
        // Check compactKRegex BEFORE currencyAmountRegex so "₹5k" parses as 5000.00 (not 5.00!)
        compactKRegex.find(rawText)?.groupValues?.getOrNull(1)?.toDoubleOrNull()?.let { kVal ->
            return (kVal * 1000.0 * 100.0).toLong()
        }
        currencyAmountRegex.find(rawText)?.groupValues?.getOrNull(1)?.let { match ->
            return toMinorUnits(match)
        }
        verbAmountRegex.find(rawText)?.groupValues?.getOrNull(1)?.let { match ->
            return toMinorUnits(match)
        }
        return null
    }

    private fun toMinorUnits(rawNumber: String): Long? {
        val normalized = rawNumber.replace(",", "")
        val parts = normalized.split(".")
        val major = parts[0].toLongOrNull() ?: return null
        val minor = when {
            parts.size == 1 -> 0L
            parts[1].length == 1 -> (parts[1].toLongOrNull() ?: 0L) * 10L
            else -> parts[1].take(2).toLongOrNull() ?: 0L
        }
        return major * 100L + minor
    }

    fun inferCategory(rawText: String): String {
        val lower = rawText.lowercase()
        return when {
            // Use word boundaries for "fee" and "ca" so "coffee" is NEVER classified as "tax"!
            Regex("""\b(?:ca|gst|tax|itr|audit|fee|fees)\b""").containsMatchIn(lower) -> "tax"
            Regex("""\b(?:dinner|lunch|breakfast|coffee|cafe|food|swiggy|zomato|restaurant)\b""").containsMatchIn(lower) -> "dining"
            Regex("""\b(?:uber|ola|cab|auto|flight|train|fuel|petrol|metro|diesel)\b""").containsMatchIn(lower) -> "transport"
            Regex("""\b(?:grocery|groceries|milk|mart|zepto|blinkit|supermarket)\b""").containsMatchIn(lower) -> "groceries"
            Regex("""\b(?:electricity|water|wifi|internet|broadband|recharge|rent)\b""").containsMatchIn(lower) -> "utilities"
            else -> "general"
        }
    }

    suspend fun logFromNaturalText(
        merchantOrParty: String,
        rawText: String
    ): Long? {
        val minorUnits = parseAmountMinorUnits(rawText) ?: return null
        val lower = rawText.lowercase()
        val isPayable = lower.contains("owe") || lower.contains("due") || lower.contains("pending") || lower.contains("payable")
        val direction = if (isPayable) "PAYABLE" else "EXPENSE"
        val status = if (isPayable) "PENDING" else "PAID"
        val category = inferCategory(rawText)
        val isTaxRelevant = category == "tax" || lower.contains("invoice") || lower.contains("deductible")

        return vaultRepository.recordFinanceTransaction(
            merchantOrParty = merchantOrParty,
            amountMinorUnits = minorUnits,
            category = category,
            direction = direction,
            isTaxRelevant = isTaxRelevant,
            status = status,
            notes = rawText
        )
    }

    suspend fun getSummary(): FinanceSummary {
        val total = graphDao.getTotalExpensesMinorUnits()
        val unpaid = graphDao.getUnpaidBills().size
        return FinanceSummary(totalExpensesMinorUnits = total, unpaidBillsCount = unpaid)
    }

    companion object {
        private val anyNumberWithFinanceVerb = Regex(
            """(?:₹|Rs\.?|INR|\$)\s*\d|\b(?:paid|spent|owe|owed|due)\b.*\b\d+(?:\.\d+)?k?\b""",
            RegexOption.IGNORE_CASE
        )

        fun hasAmountCue(rawText: String): Boolean = anyNumberWithFinanceVerb.containsMatchIn(rawText)
    }
}
