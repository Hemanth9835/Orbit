package com.praxis.orbit.repository

import com.praxis.orbit.data.FinanceTransactionEntity
import com.praxis.orbit.data.KnowledgeGraphDao
import com.praxis.orbit.data.LegalObligationEntity
import com.praxis.orbit.data.MemoryDao
import com.praxis.orbit.data.MemoryEntryEntity
import com.praxis.orbit.data.PersonEntity
import com.praxis.orbit.data.PersonInteractionEntity
import com.praxis.orbit.data.SensitivityTier
import com.praxis.orbit.data.TrustOrigin
import com.praxis.orbit.memory.KnowledgeMemoryManager
import com.praxis.orbit.security.IngestionTrustBoundary
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

/**
 * Unified Phase A Vault Repository binding People/Relationship Graph,
 * Finance/CA Ledger, Legal/Obligation Vault, and FTS Memory into one reactive boundary.
 */
class KnowledgeVaultRepository(
    private val memoryDao: MemoryDao,
    private val graphDao: KnowledgeGraphDao
) {
    val activeMemories: Flow<List<MemoryEntryEntity>> = memoryDao.observeActiveMemories()
    val people: Flow<List<PersonEntity>> = graphDao.observeAllPeople()
    val financeTransactions: Flow<List<FinanceTransactionEntity>> = graphDao.observeFinanceTransactions()
    val legalObligations: Flow<List<LegalObligationEntity>> = graphDao.observeLegalObligations()

    suspend fun saveMemory(
        category: String,
        subject: String,
        content: String,
        source: String = "user_chat",
        sensitivityTier: String = SensitivityTier.NORMAL,
        trustOrigin: String = TrustOrigin.USER_DIRECT,
        linkedPersonId: Long? = null
    ): Long {
        val safeContent = IngestionTrustBoundary.sanitizeExternalContent(content, trustOrigin)
        return memoryDao.insertMemory(
            MemoryEntryEntity(
                category = category.trim().ifBlank { "note" },
                subject = subject.trim().ifBlank { "General" },
                content = safeContent,
                source = source,
                createdAtEpochMs = System.currentTimeMillis(),
                sensitivityTier = sensitivityTier,
                trustOrigin = trustOrigin,
                linkedPersonId = linkedPersonId
            )
        )
    }

    suspend fun searchMemoryFts(query: String, limit: Int = 10): List<MemoryEntryEntity> {
        val sanitized = KnowledgeMemoryManager.sanitizeFtsQuery(query)
        if (sanitized.isBlank()) return emptyList()
        return memoryDao.searchFts(sanitized, limit)
    }

    suspend fun softDeleteMemory(id: Long) = memoryDao.setDeleted(id, true)

    suspend fun restoreMemory(id: Long) = memoryDao.setDeleted(id, false)

    suspend fun upsertPerson(
        fullName: String,
        relationshipTag: String = "friend",
        birthdayMmDd: String? = null,
        notes: String = "",
        lastContactedEpochMs: Long? = System.currentTimeMillis()
    ): Long {
        val normalized = fullName.trim().lowercase()
        val existing = graphDao.findPersonByNormalizedName(normalized)
        val now = System.currentTimeMillis()
        val entity = existing?.copy(
            relationshipTag = relationshipTag,
            birthdayMmDd = birthdayMmDd ?: existing.birthdayMmDd,
            lastContactedEpochMs = lastContactedEpochMs ?: existing.lastContactedEpochMs,
            notes = if (notes.isNotBlank()) notes else existing.notes,
            updatedAtEpochMs = now
        ) ?: PersonEntity(
            fullName = fullName.trim(),
            normalizedName = normalized,
            relationshipTag = relationshipTag,
            birthdayMmDd = birthdayMmDd,
            lastContactedEpochMs = lastContactedEpochMs,
            notes = notes,
            updatedAtEpochMs = now
        )
        return graphDao.upsertPerson(entity)
    }

    suspend fun logPersonInteraction(
        personId: Long,
        interactionType: String,
        summary: String,
        occasion: String? = null,
        occurredAtEpochMs: Long = System.currentTimeMillis()
    ): Long {
        return graphDao.insertInteraction(
            PersonInteractionEntity(
                personId = personId,
                interactionType = interactionType,
                summary = summary.trim(),
                occasion = occasion,
                occurredAtEpochMs = occurredAtEpochMs,
                createdAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun recordFinanceTransaction(
        merchantOrParty: String,
        amountMinorUnits: Long,
        currency: String = "INR",
        category: String = "general",
        direction: String = "EXPENSE",
        isTaxRelevant: Boolean = false,
        dueDateIso: String? = null,
        status: String = "PAID",
        trustOrigin: String = TrustOrigin.USER_DIRECT,
        notes: String = ""
    ): Long {
        return graphDao.insertFinanceTransaction(
            FinanceTransactionEntity(
                merchantOrParty = merchantOrParty.trim(),
                amountMinorUnits = amountMinorUnits,
                currency = currency,
                category = category,
                direction = direction,
                isTaxRelevant = isTaxRelevant,
                dueDateIso = dueDateIso,
                status = status,
                trustOrigin = trustOrigin,
                notes = IngestionTrustBoundary.sanitizeExternalContent(notes, trustOrigin),
                occurredAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun recordLegalObligation(
        title: String,
        docType: String,
        advocateOrCounterparty: String? = null,
        expiryOrDueDateIso: String? = null,
        summary: String,
        trustOrigin: String = TrustOrigin.USER_DIRECT
    ): Long {
        return graphDao.insertLegalObligation(
            LegalObligationEntity(
                title = title.trim(),
                docType = docType,
                advocateOrCounterparty = advocateOrCounterparty,
                expiryOrDueDateIso = expiryOrDueDateIso,
                summary = IngestionTrustBoundary.sanitizeExternalContent(summary, trustOrigin),
                trustOrigin = trustOrigin,
                updatedAtEpochMs = System.currentTimeMillis()
            )
        )
    }

    suspend fun exportVaultAsJsonString(): String {
        val memories = memoryDao.getAllForBackup()
        val peopleList = graphDao.getAllPeople()
        val txs = graphDao.getAllFinanceTransactions()
        val legal = graphDao.getActiveLegalObligations()

        val root = JSONObject()
        root.put("schemaVersion", 4)
        root.put("exportedAtEpochMs", System.currentTimeMillis())

        val memArray = JSONArray()
        memories.forEach { m ->
            memArray.put(
                JSONObject().apply {
                    put("category", m.category)
                    put("subject", m.subject)
                    put("content", m.content)
                    put("sensitivityTier", m.sensitivityTier)
                    put("trustOrigin", m.trustOrigin)
                    put("createdAtEpochMs", m.createdAtEpochMs)
                }
            )
        }
        root.put("memories", memArray)

        val pplArray = JSONArray()
        peopleList.forEach { p ->
            pplArray.put(
                JSONObject().apply {
                    put("fullName", p.fullName)
                    put("relationshipTag", p.relationshipTag)
                    put("birthdayMmDd", p.birthdayMmDd)
                    put("notes", p.notes)
                }
            )
        }
        root.put("people", pplArray)
        root.put("financeCount", txs.size)
        root.put("legalCount", legal.size)
        return root.toString()
    }
}
