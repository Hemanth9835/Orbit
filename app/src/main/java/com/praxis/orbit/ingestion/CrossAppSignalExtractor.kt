package com.praxis.orbit.ingestion

import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainDao
import com.praxis.orbit.data.brain.BrainEdgeRelation
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.repository.BrainRepository
import org.json.JSONObject
import java.util.Locale

enum class CrossAppSignalKind {
    PNR_TRAVEL,
    DELIVERY,
    EMI_OR_BILL,
    POLICY_RENEWAL,
    PROMISE_FOLLOW_UP,
    SHARED_LINK_ACTION
}

data class CrossAppSignal(
    val kind: CrossAppSignalKind,
    val title: String,
    val summary: String,
    val senderOrApp: String,
    val amountText: String? = null,
    val referenceCode: String? = null,
    val dateHint: String? = null,
    val url: String? = null,
    val timestampMs: Long = System.currentTimeMillis()
)

/**
 * Stage 2 Cross-App Signal Extractor (Play-Store-safe via NotificationListenerService):
 * Turns WhatsApp, Gmail, Messages, Slack, and app alerts into durable, encrypted Brain v9
 * entities & `brain_edges` linking people, bills, travel PNRs, deliveries, and Vault docs.
 * Zero cloud uploads, zero OTP scraping.
 */
object CrossAppSignalExtractor {

    private val OTP_SKIP_REGEX = Regex(
        """\b(?:otp|one\s+time\s+password|verification\s+code|do\s+not\s+share|login\s+code)\b""",
        RegexOption.IGNORE_CASE
    )
    private val PNR_REGEX = Regex(
        """\b(?:pnr|booking\s*(?:id|ref|no\.?))[:\s#-]*([A-Z0-9]{6,12})\b""",
        RegexOption.IGNORE_CASE
    )
    private val TRAVEL_CUE_REGEX = Regex(
        """\b(?:flight|train|irctc|indigo|air\s+india|vistara|spicejet|boarding|departs?|departure|bus\s+ticket)\b""",
        RegexOption.IGNORE_CASE
    )
    private val DELIVERY_CUE_REGEX = Regex(
        """\b(?:out\s+for\s+delivery|arriving\s+(?:today|tomorrow)|shipped|dispatched|delivered|package\s+from|order\s+#?\d+)\b""",
        RegexOption.IGNORE_CASE
    )
    private val RENEWAL_CUE_REGEX = Regex(
        """\b(?:policy\s+(?:expir|renew)|insurance\s+(?:expir|renew)|renewal\s+due|rc\s+expir|puc\s+expir|grace\s+period)\b""",
        RegexOption.IGNORE_CASE
    )
    private val BILL_CUE_REGEX = Regex(
        """\b(?:emi|bill\s+due|payment\s+due|autopay|minimum\s+due|total\s+due|due\s+on|due\s+tomorrow|overdue|last\s+date\s+to\s+pay)\b""",
        RegexOption.IGNORE_CASE
    )
    private val PROMISE_CUE_REGEX = Regex(
        """\b(?:please\s+send|kindly\s+share|can\s+you\s+send|send\s+(?:me\s+)?(?:the\s+)?(?:rc|insurance|invoice|pdf|document|copy)|will\s+call\s+you|let'?s\s+catch\s+up)\b""",
        RegexOption.IGNORE_CASE
    )
    private val AMOUNT_REGEX = Regex("""(?:₹|Rs\.?|INR)\s*[\d,]+(?:\.\d{1,2})?""", RegexOption.IGNORE_CASE)
    private val URL_REGEX = Regex("""https?://[^\s<>"')\]]+""", RegexOption.IGNORE_CASE)
    private val JOB_URL_HINT_REGEX = Regex(
        """linkedin\.com/(?:jobs|posts|feed)|naukri\.com|indeed\.com|wellfound\.com|greenhouse\.io|lever\.co|workday|/careers|/jobs""",
        RegexOption.IGNORE_CASE
    )
    private val SKIP_URL_HINT_REGEX = Regex(
        """unsubscribe|tracking|opt[-_]?out|wa\.me/|chat\.whatsapp\.com|youtu\.be/shorts""",
        RegexOption.IGNORE_CASE
    )
    private val BILL_PAID_REGEX = Regex(
        """\b(?:payment\s+received|paid\s+successfully|bill\s+paid|debited\s+successfully|thank\s+you\s+for\s+(?:your\s+)?payment|emi\s+(?:paid|received)|autopay\s+successful|transaction\s+successful)\b""",
        RegexOption.IGNORE_CASE
    )
    private val DATE_HINT_REGEX = Regex(
        """\b(?:\d{1,2}[/-]\d{1,2}[/-]\d{2,4}|\d{1,2}\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*(?:\s+\d{2,4})?|today|tomorrow)\b""",
        RegexOption.IGNORE_CASE
    )

    fun isBillPaidAlert(text: String): Boolean {
        if (text.length < 6) return false
        return BILL_PAID_REGEX.containsMatchIn(text)
    }

    fun extractFirstActionableUrl(text: String): String? {
        return URL_REGEX.findAll(text)
            .map { it.value.trimEnd('.', ',', ';', ')', ']') }
            .firstOrNull { url ->
                url.length >= 12 && !SKIP_URL_HINT_REGEX.containsMatchIn(url)
            }
    }

    fun extract(
        senderOrTitle: String,
        body: String,
        appLabel: String,
        timestampMs: Long = System.currentTimeMillis()
    ): CrossAppSignal? {
        val combined = "$senderOrTitle $body".trim()
        if (combined.length < 8) return null
        if (OTP_SKIP_REGEX.containsMatchIn(combined)) return null

        val amount = AMOUNT_REGEX.find(combined)?.value?.trim()
        val dateHint = DATE_HINT_REGEX.find(combined)?.value?.trim()
        val pnr = PNR_REGEX.find(combined)?.groupValues?.getOrNull(1)?.uppercase(Locale.ROOT)
        val cleanSender = senderOrTitle.trim().ifBlank { appLabel }.take(40)
        val cleanBody = body.replace(Regex("""\s+"""), " ").trim().take(160)

        return when {
            pnr != null || (TRAVEL_CUE_REGEX.containsMatchIn(combined) && dateHint != null) -> {
                val refLabel = pnr?.let { "PNR $it" } ?: "Booking"
                CrossAppSignal(
                    kind = CrossAppSignalKind.PNR_TRAVEL,
                    title = "Travel: $refLabel ($cleanSender)".take(56),
                    summary = cleanBody,
                    senderOrApp = cleanSender,
                    referenceCode = pnr,
                    dateHint = dateHint,
                    timestampMs = timestampMs
                )
            }
            RENEWAL_CUE_REGEX.containsMatchIn(combined) -> {
                CrossAppSignal(
                    kind = CrossAppSignalKind.POLICY_RENEWAL,
                    title = "Renewal: $cleanSender".take(56),
                    summary = cleanBody,
                    senderOrApp = cleanSender,
                    amountText = amount,
                    dateHint = dateHint,
                    timestampMs = timestampMs
                )
            }
            BILL_CUE_REGEX.containsMatchIn(combined) && (amount != null || dateHint != null) -> {
                val amtBit = amount?.let { " $it" }.orEmpty()
                CrossAppSignal(
                    kind = CrossAppSignalKind.EMI_OR_BILL,
                    title = "Bill Due:$amtBit ($cleanSender)".take(56),
                    summary = cleanBody,
                    senderOrApp = cleanSender,
                    amountText = amount,
                    dateHint = dateHint,
                    timestampMs = timestampMs
                )
            }
            DELIVERY_CUE_REGEX.containsMatchIn(combined) -> {
                CrossAppSignal(
                    kind = CrossAppSignalKind.DELIVERY,
                    title = "Delivery: $cleanSender".take(56),
                    summary = cleanBody,
                    senderOrApp = cleanSender,
                    dateHint = dateHint,
                    timestampMs = timestampMs
                )
            }
            PROMISE_CUE_REGEX.containsMatchIn(combined) -> {
                CrossAppSignal(
                    kind = CrossAppSignalKind.PROMISE_FOLLOW_UP,
                    title = "Follow-up: $cleanSender".take(56),
                    summary = cleanBody,
                    senderOrApp = cleanSender,
                    dateHint = dateHint,
                    timestampMs = timestampMs
                )
            }
            extractFirstActionableUrl(body) != null -> {
                val url = extractFirstActionableUrl(body)!!
                val isJobLink = JOB_URL_HINT_REGEX.containsMatchIn(url) ||
                    Regex("""\b(?:apply|job|role|hiring|opening|referral|interview)\b""", RegexOption.IGNORE_CASE)
                        .containsMatchIn(body)
                val prefix = if (isJobLink) "Job link" else "Link"
                CrossAppSignal(
                    kind = CrossAppSignalKind.SHARED_LINK_ACTION,
                    title = "$prefix: $cleanSender".take(56),
                    summary = cleanBody,
                    senderOrApp = cleanSender,
                    dateHint = dateHint,
                    url = url,
                    timestampMs = timestampMs
                )
            }
            else -> null
        }
    }

    /**
     * Persists a structured signal into Brain v9 and automatically links it via `brain_edges`
     * to matching `PERSON` or `DOCUMENT` entities (e.g., Vinayak requesting RC <-> Vehicle RC doc).
     */
    suspend fun persistAndLink(
        signal: CrossAppSignal,
        brainDao: BrainDao
    ): String {
        val repo = BrainRepository(brainDao)
        val attrs = JSONObject().apply {
            put("source", "cross_app_signal")
            put("kind", signal.kind.name)
            put("sender", signal.senderOrApp)
            signal.amountText?.let { put("amount", it) }
            signal.referenceCode?.let { put("referenceCode", it) }
            signal.dateHint?.let { put("dateHint", it) }
            signal.url?.let { put("url", it) }
            put("timestampMs", signal.timestampMs)
        }.toString()

        val signalEntityId = repo.upsertEntityWithEmbedding(
            type = BrainEntityType.FACT,
            title = signal.title,
            summary = signal.summary,
            attributesJson = attrs,
            importance = when (signal.kind) {
                CrossAppSignalKind.POLICY_RENEWAL,
                CrossAppSignalKind.PNR_TRAVEL,
                CrossAppSignalKind.EMI_OR_BILL -> 0.86f
                else -> 0.72f
            },
            sensitivity = BrainSensitivity.PRIVATE,
            trustOrigin = TrustOrigin.EXTERNAL_UNTRUSTED,
            now = signal.timestampMs
        )

        val lowerSummary = "${signal.senderOrApp} ${signal.summary}".lowercase(Locale.ROOT)
        // Link to known PERSON matching sender
        val people = runCatching { brainDao.getEntitiesByType(BrainEntityType.PERSON) }.getOrDefault(emptyList())
        for (person in people) {
            if (person.normalizedTitle.length >= 3 && lowerSummary.contains(person.normalizedTitle)) {
                repo.linkEntities(
                    sourceId = signalEntityId,
                    targetId = person.id,
                    relation = BrainEdgeRelation.MENTIONS,
                    weightStep = 0.2f,
                    now = signal.timestampMs
                )
            }
        }

        // Link to matching Vault DOCUMENT (e.g. "send RC" or "insurance renewal" <-> saved RC/Insurance doc)
        val docCues = listOf("rc", "insurance", "policy", "e-way", "eway", "invoice", "passport", "pan", "aadhaar")
            .filter { lowerSummary.contains(it) }
        if (docCues.isNotEmpty()) {
            val docs = runCatching { brainDao.getEntitiesByType(BrainEntityType.DOCUMENT) }.getOrDefault(emptyList())
            for (doc in docs) {
                val hay = "${doc.title} ${doc.summary} ${doc.attributesJson}".lowercase(Locale.ROOT)
                if (docCues.any { cue -> hay.contains(cue) }) {
                    repo.linkEntities(
                        sourceId = signalEntityId,
                        targetId = doc.id,
                        relation = BrainEdgeRelation.MENTIONS,
                        weightStep = 0.25f,
                        now = signal.timestampMs
                    )
                }
            }
        }
        return signalEntityId
    }
}
