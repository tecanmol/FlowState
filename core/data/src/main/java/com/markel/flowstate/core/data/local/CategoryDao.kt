package com.markel.flowstate.core.data.local

import androidx.room.Dao
import androidx.room.Query
import androidx.room.Update
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import com.markel.flowstate.core.domain.Category

@Dao
interface CategoryDao {

    @Query("SELECT * FROM categories WHERE deleted = 0 ORDER BY position ASC")
    fun getCategories(): Flow<List<CategoryEntity>>

    @Query("SELECT * FROM categories WHERE id = :id AND deleted = 0")
    suspend fun getCategoryById(id: Int): CategoryEntity?

    @Upsert
    suspend fun upsertCategory(category: CategoryEntity): Long

    @Query("DELETE FROM categories WHERE id = :id")
    suspend fun deleteCategory(id: Int)

    @Update
    suspend fun updateCategories(categories: List<CategoryEntity>)

    // ── One-shot query (for backup) ──────────────────────────────────

    @Query("SELECT * FROM categories WHERE deleted = 0 ORDER BY position ASC")
    suspend fun getAllCategoriesOnce(): List<CategoryEntity>

    // ── Sync queries (v22) ───────────────────────────────────────────

    @Query("SELECT * FROM categories WHERE syncId = :syncId LIMIT 1")
    suspend fun getCategoryBySyncId(syncId: String): CategoryEntity?

    @Query("SELECT * FROM categories WHERE updatedAt > :since")
    suspend fun getCategoriesChangedSince(since: Long): List<CategoryEntity>

    @Query("UPDATE categories SET deleted = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun tombstoneCategory(id: Int, updatedAt: Long): Int

    // ── Bulk operations for category deletion ────────────────────────

    @Query("UPDATE tasks SET categoryId = ${Category.GENERAL_ID}, updatedAt = (strftime('%s','now') * 1000) WHERE categoryId = :categoryId")
    suspend fun moveTasksToGeneral(categoryId: Int)

    @Query("UPDATE ideas SET categoryId = ${Category.GENERAL_ID}, updatedAt = (strftime('%s','now') * 1000) WHERE categoryId = :categoryId")
    suspend fun moveIdeasToGeneral(categoryId: Int)

    @Query("UPDATE checklists SET categoryId = ${Category.GENERAL_ID}, updatedAt = (strftime('%s','now') * 1000) WHERE categoryId = :categoryId")
    suspend fun moveCheckListsToGeneral(categoryId: Int)

    @Query("UPDATE tasks SET deleted = 1, updatedAt = (strftime('%s','now') * 1000) WHERE categoryId = :categoryId")
    suspend fun deleteTasksInCategory(categoryId: Int)

    @Query("UPDATE ideas SET deleted = 1, updatedAt = (strftime('%s','now') * 1000) WHERE categoryId = :categoryId")
    suspend fun deleteIdeasInCategory(categoryId: Int)

    @Query("UPDATE checklists SET deleted = 1, updatedAt = (strftime('%s','now') * 1000) WHERE categoryId = :categoryId")
    suspend fun deleteCheckListsInCategory(categoryId: Int)
}
