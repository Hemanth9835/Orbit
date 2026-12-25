package com.praxis.orbit.data

import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey

@Entity(
    tableName = "tasks",
    indices = [Index(value = ["dateIso", "status"])]
)
data class TaskEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0L,
    val title: String,
    val dateIso: String?,
    val startTime: String?,
    val durationMinutes: Int?,
    val actionType: String,
    val status: String,
    val createdAtEpochMs: Long,
    val sourceCalendarEventId: String? = null,
    val conflictStatus: String = "NONE"
)
