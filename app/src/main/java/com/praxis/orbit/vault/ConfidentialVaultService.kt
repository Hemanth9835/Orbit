package com.praxis.orbit.vault

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import com.praxis.orbit.data.TaskDatabase
import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.data.brain.BrainEdgeRelation
import com.praxis.orbit.data.brain.BrainEntity
import com.praxis.orbit.data.brain.BrainEntityType
import com.praxis.orbit.data.brain.BrainSensitivity
import com.praxis.orbit.memory.LocalSemanticEmbedder
import com.praxis.orbit.perception.OcrPerceptionService
import com.praxis.orbit.perception.ReceiptAndDocumentParser
import com.praxis.orbit.repository.BrainRepository
import com.praxis.orbit.security.IngestionTrustBoundary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale

data class ExpiringDocumentAlert(
    val entityId: String,
    val title: String,
    val category: String,
    val expiryDateIso: String,
    val daysRemaining: Long
)

data class VaultIngestResult(
    val entityId: String,
    val title: String,
    val category: String,
    val summary: String,
    val highlights: List<Pair<String, String>>,
    val extractedCharCount: Int,
    val sensitivity: String,
    val sourceUri: String? = null,
    val mimeType: String = "*/*",
    val autoExplanation: String = ""
)

data class VaultIndexStats(
    val docCount: Int,
    val totalBytes: Long,
    val categoryCounts: Map<String, Int>,
    val formattedSizeLabel: String
)

data class VaultSearchHit(
    val entityId: String,
    val title: String,
    val category: String,
    val snippet: String,
    val highlights: List<Pair<String, String>>,
    val score: Double,
    val sourceUri: String? = null,
    val mimeType: String = "*/*",
    val fullText: String = "",
    val displayTitle: String = title
)

/**
 * Unified One-Brain Confidential Vault Service backed directly by SQLCipher Brain v9
 * (`brain_entities`, `brain_entities_fts`, `brain_embeddings`, `brain_edges`).
 *
 * Powers Share-to-Orbit (PDF/Image/Text), '+' Drop in Quiet Paper UI, Background Gallery OCR,
 * <80ms full-text search, automatic cross-document graph linking, instant auto-explain,
 * and Gemma 4's `@Tool searchConfidentialVault` with zero cloud uploads.
 */
object ConfidentialVaultService {

    private const val MAX_STORED_CHARS = 4000
    const val MAX_INDEXED_DOCS = 1500
    private val DATE_TOKEN_PATTERN =
        """(?:\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[/-]\d{1,2}[/-]\d{2,4}|\d{1,2}\s+(?:jan|feb|mar|apr|may|jun|jul|aug|sep|sept|oct|nov|dec)[a-z]*[\s,-]+\d{2,4})"""

    private val POLICY_NO_REGEX = Regex(
        """(?:policy\s*(?:no\.?|number|#)?[:\s-]*)([A-Z0-9][A-Z0-9/-]{5,26})""",
        RegexOption.IGNORE_CASE
    )
    private val EWAY_NO_REGEX = Regex(
        """(?:e-?\s*way\s*bill\s*(?:no\.?|number|#)?[:\s-]*)(\d{10,14})""",
        RegexOption.IGNORE_CASE
    )
    private val VEHICLE_NO_REGEX = Regex(
        """\b[A-Z]{2}[\s-]?\d{1,2}[\s-]?[A-Z]{1,3}[\s-]?\d{4}\b"""
    )
    private val CHASSIS_REGEX = Regex(
        """(?:chassis\s*(?:no\.?|number)?[:\s-]*)([A-Z0-9]{8,20})""",
        RegexOption.IGNORE_CASE
    )
    private val ENGINE_REGEX = Regex(
        """(?:engine\s*(?:no\.?|number)?[:\s-]*)([A-Z0-9]{6,20})""",
        RegexOption.IGNORE_CASE
    )
    private val OWNER_REGEX = Regex(
        """(?:owner(?:'?s)?\s*name|registered\s+owner|name\s+of\s+owner)[:\s-]+([A-Za-z][A-Za-z\s.]{2,36})""",
        RegexOption.IGNORE_CASE
    )
    private val IDV_REGEX = Regex(
        """(?:idv|insured\s+declared\s+value)[:\s₹Rs.]*([\d,]+(?:\.\d{1,2})?)""",
        RegexOption.IGNORE_CASE
    )
    private val EXPIRY_SAME_LINE_REGEX = Regex(
        """(?:valid\s+(?:till|until|thru|upto|up\s*to)|validity(?:\s+upto)?|regn\.?\s*validity|expir(?:y|es|ing)(?:\s+date)?|renewal(?:\s+date)?|policy\s+end(?:\s+date)?|end\s+date|due\s+date)[:\s-]*($DATE_TOKEN_PATTERN)""",
        RegexOption.IGNORE_CASE
    )
    private val PERIOD_RANGE_REGEX = Regex(
        """(?:period\s+of\s+insurance|cover\s+period|policy\s+period|insurance\s+period|from)[:\s]*$DATE_TOKEN_PATTERN\s*(?:to|till|-|–|until)\s*(?:midnight\s+(?:of|on)\s*)?($DATE_TOKEN_PATTERN)""",
        RegexOption.IGNORE_CASE
    )
    private val EXPIRY_LABEL_ONLY_REGEX = Regex(
        """\b(?:valid\s+(?:till|until|thru|upto|up\s*to)|validity|regn\.?\s*validity|expir(?:y|es|ing)(?:\s+date)?|renewal(?:\s+date)?|period\s+of\s+insurance|policy\s+end)\b""",
        RegexOption.IGNORE_CASE
    )
    private val DATE_ONLY_REGEX = Regex("""\b($DATE_TOKEN_PATTERN)\b""", RegexOption.IGNORE_CASE)
    private val WIFI_PASS_REGEX = Regex("""(?:password|pass|pwd|wpa|key)[:\s=]+([^\s,;]{6,32})""", RegexOption.IGNORE_CASE)
    private val WIFI_SSID_REGEX = Regex("""(?:wi-?fi|network|ssid)[:\s=]+([A-Za-z0-9._-]{3,32})""", RegexOption.IGNORE_CASE)
    private val PAN_REGEX = Regex("""\b[A-Z]{5}\d{4}[A-Z]\b""")
    private val RISK_CLAUSE_REGEX = Regex(
        """\b(non-?compete|indemnif(?:y|ication)|auto-?renew|lock-?in|penalty|liquidated\s+damages|exclusive\s+rights|termination\s+fee)\b""",
        RegexOption.IGNORE_CASE
    )
    private val AMOUNT_REGEX = Regex("""(?:₹|Rs\.?|INR)\s*([\d,]+(?:\.\d{1,2})?)""", RegexOption.IGNORE_CASE)

    suspend fun ingestSharedUri(
        context: Context,
        uri: Uri,
        mimeType: String
    ): VaultIngestResult? = withContext(Dispatchers.IO) {
        runCatching {
            context.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val displayName = resolveDisplayName(context, uri)
            .ifBlank { if (mimeType == "application/pdf") "Private Document.pdf" else "Private Photo" }
        val isPdf = mimeType == "application/pdf" || displayName.endsWith(".pdf", ignoreCase = true)
        val extracted = runCatching {
            if (isPdf) {
                OcrPerceptionService.extractTextFromPdfUri(context, uri, maxPages = 6)
            } else {
                OcrPerceptionService.extractTextFromImageUri(context, uri)
            }
        }.getOrNull().orEmpty().trim()

        if (extracted.isBlank()) return@withContext null
        ingestRawText(
            context = context,
            title = displayName,
            rawText = extracted,
            sourceLabel = if (isPdf) "PDF" else "Photo OCR",
            sourceUri = uri.toString(),
            mimeType = if (isPdf) "application/pdf" else mimeType.ifBlank { "image/*" }
        )
    }

    suspend fun ingestRawText(
        context: Context,
        title: String,
        rawText: String,
        sourceLabel: String = "Note",
        sourceUri: String? = null,
        mimeType: String = "*/*"
    ): VaultIngestResult = withContext(Dispatchers.IO) {
        val sanitized = IngestionTrustBoundary.sanitizeExternalContent(
            rawText.take(MAX_STORED_CHARS),
            TrustOrigin.EXTERNAL_UNTRUSTED
        )
        val parsed = analyzeDocumentFields(title, sanitized, sourceLabel)
        val db = TaskDatabase.getInstance(context)
        val dao = db.brainDao()
        val repo = BrainRepository(dao)
        val cleanTitle = title.trim().ifBlank { parsed.category }
        val attrs = JSONObject().apply {
            put("category", parsed.category)
            put("source", sourceLabel)
            put("charCount", sanitized.length)
            put("rawText", sanitized)
            if (!sourceUri.isNullOrBlank()) put("sourceUri", sourceUri)
            if (mimeType.isNotBlank()) put("mimeType", mimeType)
            val hlJson = JSONObject()
            parsed.highlights.forEach { (k, v) -> hlJson.put(k, v) }
            put("highlights", hlJson)
        }.toString()

        val entityId = repo.upsertEntityWithEmbedding(
            type = BrainEntityType.DOCUMENT,
            title = cleanTitle,
            summary = parsed.summary,
            attributesJson = attrs,
            importance = 0.85f,
            sensitivity = parsed.sensitivity,
            trustOrigin = TrustOrigin.USER_DIRECT
        )

        // Enforce hard index cap so storage never grows unbounded (~8 MB max for 1,500 docs)
        runCatching {
            val allDocs = dao.getEntitiesByType(BrainEntityType.DOCUMENT)
            if (allDocs.size > MAX_INDEXED_DOCS) {
                allDocs.sortedBy { it.updatedAt }
                    .take(allDocs.size - MAX_INDEXED_DOCS)
                    .forEach { old -> dao.softDeleteEntity(old.id) }
            }
        }

        // Cross-document auto-linking inside Brain v9 (e.g., Bike Insurance <-> RC via Vehicle No. or Policy No.)
        runCatching {
            autoLinkRelatedDocuments(
                repo = repo,
                allDocs = dao.getEntitiesByType(BrainEntityType.DOCUMENT),
                allPeople = dao.getEntitiesByType(BrainEntityType.PERSON),
                newEntityId = entityId,
                newHighlights = parsed.highlights,
                sanitizedText = sanitized
            )
        }

        val partialResult = VaultIngestResult(
            entityId = entityId,
            title = cleanTitle,
            category = parsed.category,
            summary = parsed.summary,
            highlights = parsed.highlights,
            extractedCharCount = sanitized.length,
            sensitivity = parsed.sensitivity,
            sourceUri = sourceUri,
            mimeType = mimeType
        )
        partialResult.copy(autoExplanation = buildAutoExplanation(partialResult, sanitized))
    }

    private suspend fun autoLinkRelatedDocuments(
        repo: BrainRepository,
        allDocs: List<BrainEntity>,
        allPeople: List<BrainEntity>,
        newEntityId: String,
        newHighlights: List<Pair<String, String>>,
        sanitizedText: String
    ) {
        val keys = newHighlights
            .filter { it.first == "Vehicle" || it.first == "Policy No." || it.first == "E-Way Bill" }
            .map { it.second.replace(Regex("""[\s-]"""), "").uppercase(Locale.ROOT) }
            .filter { it.length >= 6 }
            .toSet()
        if (keys.isNotEmpty()) {
            for (other in allDocs) {
                if (other.id == newEntityId) continue
                val hay = "${other.summary} ${other.attributesJson}".replace(Regex("""[\s-]"""), "").uppercase(Locale.ROOT)
                if (keys.any { hay.contains(it) }) {
                    repo.linkEntities(
                        sourceId = newEntityId,
                        targetId = other.id,
                        relation = BrainEdgeRelation.MENTIONS,
                        weightStep = 0.25f
                    )
                }
            }
        }
        val lowerText = sanitizedText.lowercase(Locale.ROOT)
        val ownerText = newHighlights.firstOrNull { it.first == "Owner" }?.second?.lowercase(Locale.ROOT).orEmpty()
        for (person in allPeople) {
            val name = person.normalizedTitle
            if (name.length >= 3 && (lowerText.contains(name) || (ownerText.isNotBlank() && ownerText.contains(name)))) {
                repo.linkEntities(
                    sourceId = newEntityId,
                    targetId = person.id,
                    relation = BrainEdgeRelation.MENTIONS,
                    weightStep = 0.2f
                )
            }
        }
    }

    suspend fun search(
        context: Context,
        query: String,
        limit: Int = 4
    ): List<VaultSearchHit> = withContext(Dispatchers.IO) {
        val cleanQuery = query.trim()
        val db = TaskDatabase.getInstance(context)
        val dao = db.brainDao()
        val docs = dao.getEntitiesByType(BrainEntityType.DOCUMENT)
        if (docs.isEmpty()) return@withContext emptyList()
        if (cleanQuery.isBlank()) {
            return@withContext docs.take(limit).map { toHit(it, score = 1.0) }
        }

        val expandedTokens = expandQueryTokens(cleanQuery)
        val ftsIds = runCatching {
            val ftsQuery = expandedTokens.take(5).joinToString(" OR ") { "$it*" }
            if (ftsQuery.isNotBlank()) dao.searchNonSecretEntitiesFts(ftsQuery, limit = 12).map { it.id }.toSet()
            else emptySet()
        }.getOrDefault(emptySet())

        val queryVec = LocalSemanticEmbedder.embed(cleanQuery)
        val embById = dao.getActiveNonSecretEmbeddings().associateBy { it.entityId }

        val ranked = docs.map { doc ->
            val attrs = runCatching { JSONObject(doc.attributesJson) }.getOrNull()
            val rawText = attrs?.optString("rawText", "").orEmpty()
            val category = attrs?.optString("category", "").orEmpty()
            val hay = "${doc.title} $category ${doc.summary} $rawText ${doc.attributesJson}".lowercase(Locale.ROOT)
            val compactHay = hay.replace(Regex("""[\s-]+"""), "")
            val lexicalHits = if (expandedTokens.isEmpty()) 0 else expandedTokens.count { tok ->
                hay.contains(tok) || (tok.length >= 2 && compactHay.contains(tok.replace("-", "")))
            }
            val lexicalScore = if (expandedTokens.isEmpty()) 0.0 else lexicalHits.toDouble() / expandedTokens.size.toDouble()
            val ftsBoost = if (doc.id in ftsIds) 0.25 else 0.0
            val emb = embById[doc.id]
            val semanticScore = if (emb != null) {
                LocalSemanticEmbedder.cosineSimilarity(queryVec.vectorInt8, emb.vectorInt8).coerceAtLeast(0.0)
            } else 0.0
            val combined = lexicalScore * 0.60 + semanticScore * 0.40 + ftsBoost
            val hit = toHit(doc, combined)
            hit to (lexicalHits > 0 || doc.id in ftsIds)
        }.filter { (hit, hasLexicalMatch) ->
            hasLexicalMatch || hit.score >= 0.42
        }.sortedByDescending { it.first.score }
            .map { it.first }

        val alive = mutableListOf<VaultSearchHit>()
        for (hit in ranked) {
            if (alive.size >= limit) break
            if (!hit.sourceUri.isNullOrBlank() && !isSourceUriAlive(context, hit.sourceUri)) {
                runCatching { dao.softDeleteEntity(hit.entityId) }
                continue
            }
            alive += hit
        }
        alive
    }

    fun isSourceUriAlive(context: Context, uriStr: String?): Boolean {
        if (uriStr.isNullOrBlank()) return true
        val uri = runCatching { Uri.parse(uriStr) }.getOrNull() ?: return false
        return runCatching {
            val queryOk = context.contentResolver.query(
                uri,
                arrayOf(OpenableColumns.DISPLAY_NAME),
                null,
                null,
                null
            )?.use { cursor -> cursor.moveToFirst() }
            if (queryOk != null) return@runCatching queryOk
            context.contentResolver.openFileDescriptor(uri, "r")?.use { true } ?: false
        }.getOrDefault(false)
    }

    suspend fun getAutoGroupedDocuments(
        context: Context,
        limit: Int = 60
    ): List<VaultSearchHit> = withContext(Dispatchers.IO) {
        val docs = runCatching {
            TaskDatabase.getInstance(context).brainDao().getEntitiesByType(BrainEntityType.DOCUMENT)
        }.getOrDefault(emptyList())
        docs.sortedByDescending { it.updatedAt }.take(limit).map { toHit(it, score = 1.0) }
    }

    suspend fun estimateIndexStats(context: Context): VaultIndexStats = withContext(Dispatchers.IO) {
        val docs = runCatching {
            TaskDatabase.getInstance(context).brainDao().getEntitiesByType(BrainEntityType.DOCUMENT)
        }.getOrDefault(emptyList())
        computeIndexStats(docs)
    }

    internal fun computeIndexStats(docs: List<BrainEntity>): VaultIndexStats {
        var totalBytes = 0L
        val counts = linkedMapOf<String, Int>()
        for (doc in docs) {
            // Text + metadata bytes + ~384-byte INT8 embedding + ~128-byte overhead
            totalBytes += (doc.title.length + doc.summary.length + doc.attributesJson.length).toLong() + 512L
            val cat = runCatching { JSONObject(doc.attributesJson).optString("category", "Document") }
                .getOrDefault("Document")
                .ifBlank { "Document" }
            counts[cat] = (counts[cat] ?: 0) + 1
        }
        return VaultIndexStats(
            docCount = docs.size,
            totalBytes = totalBytes,
            categoryCounts = counts,
            formattedSizeLabel = formatIndexSizeLabel(totalBytes)
        )
    }

    internal fun formatIndexSizeLabel(bytes: Long): String {
        if (bytes <= 0L) return "0 KB"
        val kb = bytes / 1024.0
        return if (kb < 1024.0) {
            "${kb.toInt().coerceAtLeast(1)} KB"
        } else {
            String.format(Locale.US, "%.1f MB", kb / 1024.0)
        }
    }

    internal fun findDeletedDocIds(
        docs: List<BrainEntity>,
        sourceLabelFilter: String,
        liveUris: Set<String>
    ): List<String> {
        val deleted = mutableListOf<String>()
        for (doc in docs) {
            val attrs = runCatching { JSONObject(doc.attributesJson) }.getOrNull() ?: continue
            val src = attrs.optString("source", "")
            val uri = attrs.optString("sourceUri", "")
            if (src.equals(sourceLabelFilter, ignoreCase = true) && uri.isNotBlank() && uri !in liveUris) {
                deleted += doc.id
            }
        }
        return deleted
    }

    suspend fun getLatestUploadedDocument(context: Context): VaultSearchHit? = withContext(Dispatchers.IO) {
        val docs = runCatching {
            TaskDatabase.getInstance(context).brainDao().getEntitiesByType(BrainEntityType.DOCUMENT)
        }.getOrDefault(emptyList())
        docs.maxByOrNull { it.updatedAt }?.let { toHit(it, score = 1.0) }
    }

    suspend fun buildRecentVaultDigest(context: Context, limit: Int = 3): String = withContext(Dispatchers.IO) {
        val docs = runCatching {
            TaskDatabase.getInstance(context).brainDao().getEntitiesByType(BrainEntityType.DOCUMENT)
        }.getOrDefault(emptyList())
            .sortedByDescending { it.updatedAt }
            .take(limit)
        if (docs.isEmpty()) return@withContext ""
        docs.joinToString("\n") { entity ->
            val hit = toHit(entity, 1.0)
            val hl = hit.highlights.take(4).joinToString(", ") { "${it.first}: ${it.second}" }
            val extra = if (hl.isNotBlank()) " [$hl]" else ""
            "- ${hit.title} (${hit.category})$extra: ${hit.snippet.take(120)}"
        }
    }

    suspend fun getVaultCount(context: Context): Int = withContext(Dispatchers.IO) {
        runCatching {
            TaskDatabase.getInstance(context).brainDao().getEntitiesByType(BrainEntityType.DOCUMENT).size
        }.getOrDefault(0)
    }

    suspend fun findExpiringDocuments(
        context: Context,
        withinDays: Long = 30L,
        today: LocalDate = LocalDate.now()
    ): List<ExpiringDocumentAlert> = withContext(Dispatchers.IO) {
        val docs = runCatching {
            TaskDatabase.getInstance(context).brainDao().getEntitiesByType(BrainEntityType.DOCUMENT)
        }.getOrDefault(emptyList())
        detectExpiringFromEntities(docs, withinDays, today)
    }

    internal fun detectExpiringFromEntities(
        docs: List<BrainEntity>,
        withinDays: Long = 30L,
        today: LocalDate = LocalDate.now()
    ): List<ExpiringDocumentAlert> {
        val alerts = mutableListOf<ExpiringDocumentAlert>()
        val expiryKeys = listOf("Expiry / Valid Till", "Valid Until", "Regn Validity")
        for (doc in docs) {
            val attrs = runCatching { JSONObject(doc.attributesJson) }.getOrNull() ?: continue
            val category = attrs.optString("category", "Document")
            val hl = attrs.optJSONObject("highlights") ?: continue
            val rawExpiry = expiryKeys.firstNotNullOfOrNull { k ->
                hl.optString(k, "").takeIf { it.isNotBlank() }
            }.orEmpty()
            val parsedDate = parseFlexibleDate(rawExpiry) ?: continue
            val days = ChronoUnit.DAYS.between(today, parsedDate)
            if (days in -7L..withinDays) {
                alerts += ExpiringDocumentAlert(
                    entityId = doc.id,
                    title = doc.title,
                    category = category,
                    expiryDateIso = parsedDate.toString(),
                    daysRemaining = days
                )
            }
        }
        return alerts.sortedBy { it.daysRemaining }
    }

    internal fun parseFlexibleDate(raw: String): LocalDate? {
        val clean = raw.trim()
            .replace(",", " ")
            .replace(Regex("""\s+"""), " ")
        if (clean.isBlank()) return null
        val formatters = listOf(
            DateTimeFormatter.ofPattern("yyyy-MM-dd", Locale.US),
            DateTimeFormatter.ofPattern("yyyy/MM/dd", Locale.US),
            DateTimeFormatter.ofPattern("d MMM yyyy", Locale.US),
            DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.US),
            DateTimeFormatter.ofPattern("d MMM yy", Locale.US),
            DateTimeFormatter.ofPattern("d MMMM yy", Locale.US),
            DateTimeFormatter.ofPattern("dd/MM/yyyy", Locale.US),
            DateTimeFormatter.ofPattern("d/M/yyyy", Locale.US),
            DateTimeFormatter.ofPattern("dd-MM-yyyy", Locale.US),
            DateTimeFormatter.ofPattern("d-M-yyyy", Locale.US),
            DateTimeFormatter.ofPattern("dd/MM/yy", Locale.US),
            DateTimeFormatter.ofPattern("dd-MM-yy", Locale.US)
        )
        for (fmt in formatters) {
            val hit = runCatching { LocalDate.parse(clean, fmt) }.getOrNull()
            if (hit != null) return hit
        }
        return null
    }

    internal data class ParsedVaultDoc(
        val category: String,
        val summary: String,
        val highlights: List<Pair<String, String>>,
        val sensitivity: String
    )

    internal fun extractExpiryDate(text: String): String? {
        PERIOD_RANGE_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()?.let { return it }
        EXPIRY_SAME_LINE_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()?.let { return it }

        // Multi-line fallback: label on line i, date on line i or i+1
        val lines = text.lines().map { it.trim() }.filter { it.isNotBlank() }
        for (i in lines.indices) {
            if (EXPIRY_LABEL_ONLY_REGEX.containsMatchIn(lines[i])) {
                val combinedNext = listOfNotNull(lines.getOrNull(i), lines.getOrNull(i + 1)).joinToString(" ")
                val dates = DATE_ONLY_REGEX.findAll(combinedNext).map { it.groupValues[1].trim() }.toList()
                if (dates.size >= 2) return dates.last()
                if (dates.size == 1) return dates.first()
            }
        }
        return null
    }

    internal fun buildAutoExplanation(result: VaultIngestResult, rawText: String = ""): String {
        val hlText = result.highlights.take(4).joinToString(" · ") { "${it.first}: ${it.second}" }
        val openHint = if (!result.sourceUri.isNullOrBlank()) " Tap Open anytime to view the original." else ""
        return when {
            hlText.isNotBlank() ->
                "This looks like a ${result.category} (\"${result.title}\"). Key details: $hlText.$openHint"
            rawText.isNotBlank() -> {
                val snippet = rawText.replace(Regex("""\s+"""), " ").trim().take(140)
                "I read \"${result.title}\" as ${result.category}: \"$snippet\"$openHint"
            }
            else ->
                "Saved \"${result.title}\" privately as ${result.category} (${result.extractedCharCount} characters indexed).$openHint"
        }
    }

    internal fun analyzeDocumentFields(title: String, text: String, sourceLabel: String): ParsedVaultDoc {
        val lower = "${title.lowercase(Locale.ROOT)} ${text.lowercase(Locale.ROOT)}"
        val highlights = mutableListOf<Pair<String, String>>()
        val receipt = ReceiptAndDocumentParser.parseReceipt(text)

        val category = when {
            lower.contains("e-way bill") || lower.contains("eway bill") || lower.contains("e way bill") ->
                "E-Way Bill"
            lower.contains("registration certificate") || lower.contains("certificate of registration") ||
                lower.contains("chassis") || lower.contains("regn. no") || lower.contains("regn no") ||
                Regex("""\brc\b""").containsMatchIn(lower) ->
                "Vehicle RC"
            lower.contains("insurance") || lower.contains("policy") || lower.contains("idv") ||
                lower.contains("two wheeler") || lower.contains("motor policy") || lower.contains("own damage") ||
                lower.contains("third party") ->
                "Insurance Policy"
            lower.contains("wi-fi") || lower.contains("wifi") || lower.contains("ssid") ->
                "Wi-Fi / Screenshot"
            lower.contains("hba1c") || lower.contains("hemoglobin") || lower.contains("cholesterol") ||
                lower.contains("lab report") || lower.contains("prescription") ->
                "Medical & Health"
            lower.contains("agreement") || lower.contains("nda") || lower.contains("lease") ||
                lower.contains("contract") || lower.contains("clause") ->
                "Contract & Legal"
            lower.contains("bank") || lower.contains("statement") || lower.contains("upi") ||
                lower.contains("invoice") || receipt.amountText != null ->
                "Finance & Bills"
            lower.contains("pan") || lower.contains("aadhaar") || lower.contains("passport") ->
                "ID Document"
            else -> "Private $sourceLabel"
        }

        EWAY_NO_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { highlights += "E-Way Bill" to it }
        POLICY_NO_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { highlights += "Policy No." to it }
        VEHICLE_NO_REGEX.find(text)?.value?.let { highlights += "Vehicle" to it.uppercase(Locale.ROOT) }
        OWNER_REGEX.find(text)?.groupValues?.getOrNull(1)?.trim()?.let { highlights += "Owner" to it }
        CHASSIS_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { highlights += "Chassis" to it }
        ENGINE_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { highlights += "Engine" to it }
        IDV_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { highlights += "IDV" to "₹$it" }
        WIFI_SSID_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { highlights += "Network" to it }
        WIFI_PASS_REGEX.find(text)?.groupValues?.getOrNull(1)?.let { highlights += "Password" to it }

        extractExpiryDate(text)?.let { expiry ->
            val label = when (category) {
                "E-Way Bill" -> "Valid Until"
                "Vehicle RC" -> "Regn Validity"
                else -> "Expiry / Valid Till"
            }
            highlights += label to expiry
        }

        (receipt.amountText ?: AMOUNT_REGEX.find(text)?.value)?.let {
            if (highlights.none { h -> h.first == "Amount" }) highlights += "Amount" to it
        }
        receipt.dateText?.let {
            if (highlights.none { h -> h.first.contains("Expiry") || h.first.contains("Valid") }) {
                highlights += "Date" to it
            }
        }
        PAN_REGEX.find(text)?.value?.let { highlights += "PAN" to "${it.take(2)}••••${it.takeLast(2)}" }

        val riskFlags = RISK_CLAUSE_REGEX.findAll(text).map { it.value.lowercase(Locale.ROOT) }.distinct().take(3).toList()
        if (riskFlags.isNotEmpty()) {
            highlights += "Clauses Flagged" to riskFlags.joinToString(", ")
        }

        // PRIVATE keeps encrypted SQLCipher storage + local search while blocking any cloud egress.
        val sensitivity = BrainSensitivity.PRIVATE

        val compactBody = text.replace(Regex("""\s+"""), " ").trim().take(280)
        val summary = if (highlights.isNotEmpty()) {
            "${highlights.take(4).joinToString(" · ") { "${it.first}: ${it.second}" }} — $compactBody"
        } else {
            compactBody.ifBlank { "Saved privately on-device." }
        }
        return ParsedVaultDoc(
            category = category,
            summary = summary.take(460),
            highlights = highlights.take(6),
            sensitivity = sensitivity
        )
    }

    private fun expandQueryTokens(rawQuery: String): Set<String> {
        val base = rawQuery.lowercase(Locale.ROOT)
            .split(Regex("""[\s,.;:!?/]+"""))
            .filter { (it.length >= 2 || it == "rc") && it !in QUERY_STOPWORDS }
            .toMutableSet()

        if ("rc" in base) {
            base += listOf("registration", "vehicle", "chassis", "owner")
        }
        if ("bike" in base || "scooter" in base || "motorcycle" in base) {
            base += listOf("insurance", "policy", "vehicle", "two wheeler", "motor")
        }
        if ("insurance" in base || "policy" in base) {
            base += listOf("expiry", "valid", "renewal", "idv")
        }
        if ("eway" in base || "e-way" in base) {
            base += listOf("e-way", "eway", "bill", "valid")
        }
        return base
    }

    /**
     * Ultra-fast (<20ms) lexical Spotlight lookup for keystroke-by-keystroke typing.
     * Skips MiniLM vector inference so typing "rc" or "ins" floats rows up instantaneously.
     */
    suspend fun instantSpotlightMatch(
        context: Context,
        partialQuery: String,
        limit: Int = 4
    ): List<VaultSearchHit> = withContext(Dispatchers.IO) {
        val clean = partialQuery.trim()
        if (clean.length < 2) return@withContext emptyList()
        val tokens = expandQueryTokens(clean)
        if (tokens.isEmpty()) return@withContext emptyList()

        val dao = TaskDatabase.getInstance(context).brainDao()
        val docs = runCatching { dao.getEntitiesByType(BrainEntityType.DOCUMENT) }.getOrDefault(emptyList())
        if (docs.isEmpty()) return@withContext emptyList()

        val matches = docs.mapNotNull { doc ->
            val attrs = runCatching { JSONObject(doc.attributesJson) }.getOrNull()
            val cat = attrs?.optString("category", "").orEmpty()
            val rawText = attrs?.optString("rawText", "").orEmpty()
            val hay = "${doc.title} $cat ${doc.summary} $rawText".lowercase(Locale.ROOT)
            val hits = tokens.count { tok -> hay.contains(tok) }
            if (hits == 0) return@mapNotNull null
            val hit = toHit(doc, hits.toDouble() / tokens.size.toDouble())
            hit
        }.sortedWith(compareByDescending<VaultSearchHit> { it.score }.thenByDescending { it.title.length })

        val alive = mutableListOf<VaultSearchHit>()
        for (h in matches) {
            if (alive.size >= limit) break
            if (!h.sourceUri.isNullOrBlank() && !isSourceUriAlive(context, h.sourceUri)) {
                runCatching { dao.softDeleteEntity(h.entityId) }
                continue
            }
            alive += h
        }
        alive
    }

    internal fun formatHumanTitle(
        category: String,
        rawTitle: String,
        highlights: List<Pair<String, String>>
    ): String {
        fun hl(key: String) = highlights.firstOrNull { it.first.equals(key, ignoreCase = true) }?.second?.trim()
        val vehicle = hl("Vehicle")
        val expiry = hl("Expiry / Valid Till") ?: hl("Valid Until") ?: hl("Regn Validity")
        val amount = hl("Amount")
        val network = hl("Network")

        return when {
            category == "Vehicle RC" && !vehicle.isNullOrBlank() -> "Vehicle RC · $vehicle"
            category == "Vehicle RC" -> "Vehicle RC"
            category == "Insurance Policy" && !vehicle.isNullOrBlank() -> "Insurance · $vehicle"
            category == "Insurance Policy" && !expiry.isNullOrBlank() -> "Insurance · $expiry"
            category == "Insurance Policy" -> "Insurance Policy"
            category == "E-Way Bill" && !expiry.isNullOrBlank() -> "E-Way Bill · $expiry"
            category == "E-Way Bill" -> "E-Way Bill"
            category == "Wi-Fi / Screenshot" && !network.isNullOrBlank() -> "Wi-Fi · $network"
            category == "Finance & Bills" && !amount.isNullOrBlank() -> "Bill · $amount"
            category == "ID Document" -> "ID Document"
            category == "Medical & Health" -> "Health Report"
            category == "Contract & Legal" -> "Contract · ${rawTitle.substringBeforeLast('.')}"
            else -> rawTitle
        }
    }

    private fun toHit(entity: BrainEntity, score: Double): VaultSearchHit {
        val attrs = runCatching { JSONObject(entity.attributesJson) }.getOrNull()
        val category = attrs?.optString("category", "Vault").orEmpty().ifBlank { "Vault" }
        val sourceUri = attrs?.optString("sourceUri", "")?.takeIf { it.isNotBlank() }
        val mimeType = attrs?.optString("mimeType", "*/*").orEmpty().ifBlank { "*/*" }
        val fullText = attrs?.optString("rawText", "").orEmpty().ifBlank { entity.summary }
        val hlList = mutableListOf<Pair<String, String>>()
        val hlObj = attrs?.optJSONObject("highlights")
        if (hlObj != null) {
            val keys = hlObj.keys()
            while (keys.hasNext()) {
                val k = keys.next()
                hlList += k to hlObj.optString(k, "")
            }
        }
        return VaultSearchHit(
            entityId = entity.id,
            title = entity.title,
            category = category,
            snippet = entity.summary.take(220),
            highlights = hlList,
            score = score,
            sourceUri = sourceUri,
            mimeType = mimeType,
            fullText = fullText,
            displayTitle = formatHumanTitle(category, entity.title, hlList)
        )
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                if (c.moveToFirst()) c.getString(0).orEmpty() else ""
            }.orEmpty()
        }.getOrDefault("")
    }

    private val QUERY_STOPWORDS = setOf(
        "find", "show", "check", "where", "what", "when", "from", "about", "that", "this",
        "with", "have", "your", "mine", "saved", "vault", "file", "pdf", "photo", "photos",
        "image", "images", "picture", "pictures", "screenshot", "screenshots", "gallery",
        "search", "look", "give", "tell", "does", "expire", "fetch", "want", "went", "could",
        "would", "should", "please", "help", "you", "the", "for", "last", "date", "whole",
        "there", "some", "written", "given", "already", "access", "referring", "believe",
        "something", "document", "documents", "need", "those", "these", "same", "over",
        "into", "which", "elaborate", "downloaded", "are", "was", "were", "has", "had",
        "can", "will", "just", "any", "all", "out", "not", "don", "its", "like"
    )
}
