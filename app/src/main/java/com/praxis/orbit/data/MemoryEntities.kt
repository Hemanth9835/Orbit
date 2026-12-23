package com.praxis.orbit.data

import androidx.room.Entity
import androidx.room.Fts4
import androidx.room.Index
import androidx.room.PrimaryKey

object SensitivityTier {
    const val NORMAL = "NORMAL"
    const val FINANCIAL = "FINANCIAL"
    const val SECRET = "SECRET"
}

object TrustOrigin {
    const val USER_DIRECT = "USER_DIRECT"
    const val CAMERA_OCR = "CAMERA_OCR"
    const val LOCAL_PDF = "LOCAL_PDF"
    const val CALENDAR_READONLY = "CALENDAR_READONLY"
    const val EXTERNAL_UNTRUSTED = "EXTERNAL_UNTRUSTED"
}

@Entity(
    tableName = "memory_entries",
    indices = [
        Index(value = ["sensitivityTier", "category"]),
        Index(value = ["isDeleted", "createdAtEpochMs"])
    ]
)
data class MemoryEntryEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val category: String, // "fact", "preference", "study_topic", "note", "secret", "financial", "document", "image"
    val subject: String,
    val content: String,
    val source: String, // "user_chat", "task_execution", "manual", "auto_chat", "document_import", "gallery_image"
    val createdAtEpochMs: Long,
    val sensitivityTier: String = SensitivityTier.NORMAL,
    val trustOrigin: String = TrustOrigin.USER_DIRECT,
    val linkedPersonId: Long? = null,
    val expiresAtEpochMs: Long? = null,
    val isDeleted: Boolean = false
)

@Fts4(contentEntity = MemoryEntryEntity::class)
@Entity(tableName = "memory_entries_fts")
data class MemoryEntryFtsEntity(
    val subject: String,
    val content: String,
    val category: String
)
