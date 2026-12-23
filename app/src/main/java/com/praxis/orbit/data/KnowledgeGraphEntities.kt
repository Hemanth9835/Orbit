package com.praxis.orbit.data

import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "people",
    indices = [
        Index(value = ["normalizedName"]),
        Index(value = ["birthdayMmDd"]),
        Index(value = ["lastContactedEpochMs"])
    ]
)
data class PersonEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val fullName: String,
    val normalizedName: String,
    val relationshipTag: String = "friend", // "friend", "family", "colleague", "advocate", "ca"
    val birthdayMmDd: String? = null, // "MM-dd", e.g. "10-14"
    val anniversaryMmDd: String? = null,
    val lastContactedEpochMs: Long? = null,
    val checkInCadenceDays: Int? = 90,
    val notes: String = "",
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "person_interactions",
    foreignKeys = [
        ForeignKey(
            entity = PersonEntity::class,
            parentColumns = ["id"],
            childColumns = ["personId"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["personId", "occurredAtEpochMs"])
    ]
)
data class PersonInteractionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val personId: Long,
    val interactionType: String, // "met", "called", "gift_given", "gift_received", "promise", "note"
    val summary: String,
    val occasion: String? = null,
    val occurredAtEpochMs: Long,
    val createdAtEpochMs: Long
)

@Entity(
    tableName = "finance_transactions",
    indices = [
        Index(value = ["status", "dueDateIso"]),
        Index(value = ["category", "occurredAtEpochMs"])
    ]
)
data class FinanceTransactionEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val merchantOrParty: String,
    val amountMinorUnits: Long, // stored in paise/cents to prevent floating-point drift
    val currency: String = "INR",
    val category: String = "general",
    val direction: String = "EXPENSE", // "EXPENSE", "INCOME", "PAYABLE", "RECEIVABLE"
    val isTaxRelevant: Boolean = false,
    val dueDateIso: String? = null,
    val status: String = "PAID", // "PAID", "PENDING", "OVERDUE"
    val trustOrigin: String = TrustOrigin.USER_DIRECT,
    val notes: String = "",
    val occurredAtEpochMs: Long
)

@Entity(
    tableName = "legal_obligations",
    indices = [
        Index(value = ["status", "expiryOrDueDateIso"])
    ]
)
data class LegalObligationEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val title: String,
    val docType: String, // "contract", "nda", "tax_notice", "id_doc", "lease", "advocate_note"
    val advocateOrCounterparty: String? = null,
    val effectiveDateIso: String? = null,
    val expiryOrDueDateIso: String? = null,
    val reminderDaysBefore: Int = 14,
    val summary: String,
    val status: String = "ACTIVE", // "ACTIVE", "RENEWAL_DUE", "CLOSED"
    val trustOrigin: String = TrustOrigin.USER_DIRECT,
    val updatedAtEpochMs: Long
)

@Entity(
    tableName = "raw_signal_events",
    indices = [
        Index(value = ["isProcessed", "occurredAtEpochMs"]),
        Index(value = ["sourceType", "occurredAtEpochMs"])
    ]
)
data class RawSignalEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val sourceType: String, // "SMS", "MEDIA_OCR", "USAGE_ROUTINE", "CALL_LOG", "NOTIFICATION"
    val summary: String,
    val metadataJson: String = "{}",
    val occurredAtEpochMs: Long,
    val isProcessed: Boolean = false
)

@Entity(
    tableName = "user_persona_traits",
    indices = [Index(value = ["traitKey"], unique = true)]
)
data class UserPersonaTraitEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0L,
    val traitKey: String, // e.g. "wake_window", "sleep_window", "top_spend_category", "inner_circle"
    val traitValue: String,
    val confidence: Float = 0.5f,
    val evidenceCount: Int = 1,
    val updatedAtEpochMs: Long
)
