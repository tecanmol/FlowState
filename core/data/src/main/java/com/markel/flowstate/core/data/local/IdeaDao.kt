package com.markel.flowstate.core.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface IdeaDao {
    @Query("SELECT * FROM ideas WHERE deleted = 0 ORDER BY position ASC, createdAt DESC")
    fun getIdeas(): Flow<List<IdeaEntity>>

    @Upsert
    suspend fun upsertIdea(idea: IdeaEntity): Long

    @Delete
    suspend fun deleteIdea(idea: IdeaEntity)

    @Query("SELECT * FROM ideas WHERE id = :id AND deleted = 0")
    suspend fun getIdeaById(id: Int): IdeaEntity?

    @Update
    suspend fun updateIdeas(ideas: List<IdeaEntity>)

    // ── One-shot query (for backup) ──────────────────────────────────

    @Query("SELECT * FROM ideas WHERE deleted = 0 ORDER BY position ASC, createdAt DESC")
    suspend fun getAllIdeasOnce(): List<IdeaEntity>

    // ── Sync queries (v22) ───────────────────────────────────────────

    @Query("SELECT * FROM ideas WHERE syncId = :syncId LIMIT 1")
    suspend fun getIdeaBySyncId(syncId: String): IdeaEntity?

    @Query("SELECT * FROM ideas WHERE updatedAt > :since")
    suspend fun getIdeasChangedSince(since: Long): List<IdeaEntity>

    @Query("UPDATE ideas SET deleted = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun tombstoneIdea(id: Int, updatedAt: Long): Int
}