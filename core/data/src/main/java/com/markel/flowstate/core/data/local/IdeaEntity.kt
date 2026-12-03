package com.markel.flowstate.core.data.local

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "ideas")
data class IdeaEntity(
    @PrimaryKey(autoGenerate = true) val id: Int = 0,
    val title: String,
    val content: String,
    val createdAt: Long,
    val color: Long,
    val position: Int = 0,
    val categoryId: Int? = null,
    // ── Sync (v22) ──────────────────────────────────────────────────
    @ColumnInfo(defaultValue = "''")
    val syncId: String = "",
    @ColumnInfo(defaultValue = "0")
    val updatedAt: Long = 0L,
    @ColumnInfo(defaultValue = "0")
    val deleted: Boolean = false
)