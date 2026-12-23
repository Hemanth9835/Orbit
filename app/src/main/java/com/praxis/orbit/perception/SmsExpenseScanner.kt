package com.praxis.orbit.perception

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.provider.Telephony
import androidx.core.content.ContextCompat

data class SmsTransactionCandidate(
    val sender: String,
    val merchantOrParty: String,
    val amountMinorUnits: Long,
    val isPayable: Boolean,
    val category: String,
    val rawBody: String,
    val timestampMs: Long
)

/**
 * Offline SMS Inbox Bill & Expense Auto-Scanner (Category B -> Category A).
 * Filters out OTPs/promos at ingestion time and extracts only transactional debits & bills due.
 */
object SmsExpenseScanner {

    private val noiseKeywords = listOf(
        "otp", "one time password", "verification code", "do not share",
        "pre-approved", "loan offer", "win ", "lottery", "click here",
        "credited", "refund", "cashback", "received", "get cashback", "avl limit"
    )

    private val txKeywords = listOf(
        "debited", "spent", "paid", "payment of", "bill", "due", "emi", "invoice", "autopay", "charged"
    )

    private val amountRegex = Regex("""(?:₹|Rs\.?|INR|\$)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)
    private val merchantRegex = Regex(
        """\b(?:at|to|towards|for)\s+([A-Za-z0-9][A-Za-z0-9\s&._-]{1,24}?)(?:\s+(?:on|via|ref|upi|avl|bal|$)|[.,]|\z)""",
        RegexOption.IGNORE_CASE
    )

    fun parseTransactionalSms(
        sender: String,
        body: String,
        timestampMs: Long = System.currentTimeMillis()
    ): SmsTransactionCandidate? {
        val lower = body.lowercase()
        if (noiseKeywords.any { lower.contains(it) }) return null
        if (txKeywords.none { lower.contains(it) }) return null

        val rawAmt = amountRegex.find(body)?.groupValues?.getOrNull(1)?.replace(",", "") ?: return null
        val parts = rawAmt.split(".")
        val major = parts[0].toLongOrNull() ?: return null
        val minor = when {
            parts.size == 1 -> 0L
            parts[1].length == 1 -> (parts[1].toLongOrNull() ?: 0L) * 10L
            else -> parts[1].take(2).toLongOrNull() ?: 0L
        }
        val minorUnits = major * 100L + minor
        if (minorUnits <= 0L) return null

        val alreadyPaid = lower.contains("has been paid") || lower.contains("paid successfully") ||
            lower.contains("debited") || lower.contains("spent") || lower.contains("payment received")
        val isPayable = !alreadyPaid && (
            lower.contains("due") || lower.contains("bill") || lower.contains("emi") || lower.contains("invoice")
            )
        val merchant = merchantRegex.find(body)?.groupValues?.getOrNull(1)?.trim()
            ?.takeIf { it.isNotBlank() }
            ?: sender.ifBlank { "SMS Expense" }

        val category = when {
            listOf("electricity", "water", "gas", "broadband", "wifi", "recharge").any { lower.contains(it) } -> "utilities"
            listOf("swiggy", "zomato", "cafe", "restaurant", "dinner", "food").any { lower.contains(it) } -> "dining"
            listOf("uber", "ola", "irctc", "fuel", "petrol", "metro").any { lower.contains(it) } -> "transport"
            listOf("gst", "tax", "ca ", "itr").any { lower.contains(it) } -> "tax"
            else -> "general"
        }

        return SmsTransactionCandidate(
            sender = sender,
            merchantOrParty = merchant,
            amountMinorUnits = minorUnits,
            isPayable = isPayable,
            category = category,
            rawBody = body.take(280),
            timestampMs = timestampMs
        )
    }

    fun scanInbox(context: Context, limit: Int = 60): List<SmsTransactionCandidate> {
        val granted = ContextCompat.checkSelfPermission(
            context,
            Manifest.permission.READ_SMS
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) return emptyList()

        val results = mutableListOf<SmsTransactionCandidate>()
        val projection = arrayOf(Telephony.Sms.ADDRESS, Telephony.Sms.BODY, Telephony.Sms.DATE)
        runCatching {
            context.contentResolver.query(
                Telephony.Sms.Inbox.CONTENT_URI,
                projection,
                null,
                null,
                "${Telephony.Sms.DATE} DESC"
            )?.use { cursor ->
                var scanned = 0
                val addrIdx = cursor.getColumnIndex(Telephony.Sms.ADDRESS)
                val bodyIdx = cursor.getColumnIndex(Telephony.Sms.BODY)
                val dateIdx = cursor.getColumnIndex(Telephony.Sms.DATE)
                while (cursor.moveToNext() && scanned < limit) {
                    scanned++
                    val addr = if (addrIdx >= 0) cursor.getString(addrIdx).orEmpty() else ""
                    val body = if (bodyIdx >= 0) cursor.getString(bodyIdx).orEmpty() else ""
                    val date = if (dateIdx >= 0) cursor.getLong(dateIdx) else System.currentTimeMillis()
                    parseTransactionalSms(addr, body, date)?.let { results += it }
                }
            }
        }
        return results
    }
}
