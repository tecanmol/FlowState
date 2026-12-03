package com.markel.flowstate.core.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface CheckListDao {
    @Transaction
    @Query("SELECT * FROM checklists WHERE deleted = 0 ORDER BY position ASC")
    fun getListsWithItems(): Flow<List<CheckListWithItems>>

    @Upsert
    suspend fun upsertListEntity(list: CheckListEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertListItems(items: List<CheckListItemEntity>)

    @Query("DELETE FROM checklist_items WHERE listId = :listId")
    suspend fun deleteItemsByListId(listId: Int)

    @Delete
    suspend fun deleteListEntity(list: CheckListEntity)

    @Update
    suspend fun updateCheckLists(lists: List<CheckListEntity>)

    @Transaction
    suspend fun upsertFullList(list: CheckListEntity, items: List<CheckListItemEntity>): Int  {
        // We save/update the parent
        val listId = upsertListEntity(list).toInt()

        // Determine real ID
        val finalId = if (list.id == 0) listId else list.id

        // Tombstone items removed in the editor so removals sync.
        val now = System.currentTimeMillis()
        val keepIds = items.map { it.id }
        if (keepIds.isEmpty()) {
            tombstoneItemsByListId(finalId, now)
        } else {
            tombstoneItemsNotIn(finalId, keepIds, now)
        }

        // Insert new subitems
        val itemsWithId = items.map { it.copy(listId = finalId) }
        insertListItems(itemsWithId)

        return finalId
    }

    // ── One-shot query (for backup) ──────────────────────────────────

    @Transaction
    @Query("SELECT * FROM checklists WHERE deleted = 0 ORDER BY position ASC")
    suspend fun getAllListsOnce(): List<CheckListWithItems>

    @Query("UPDATE checklist_items SET deleted = 1, updatedAt = :updatedAt WHERE listId = :listId")
    suspend fun tombstoneItemsByListId(listId: Int, updatedAt: Long)

    @Query("UPDATE checklist_items SET deleted = 1, updatedAt = :updatedAt WHERE listId = :listId AND id NOT IN (:keepIds)")
    suspend fun tombstoneItemsNotIn(listId: Int, keepIds: List<String>, updatedAt: Long)

    // ── Sync queries (v22) ───────────────────────────────────────────

    @Query("SELECT * FROM checklists WHERE id = :id")
    suspend fun getListEntityById(id: Int): CheckListEntity?

    @Query("SELECT * FROM checklists WHERE syncId = :syncId LIMIT 1")
    suspend fun getListBySyncId(syncId: String): CheckListEntity?

    @Query("SELECT * FROM checklists WHERE updatedAt > :since")
    suspend fun getListsChangedSince(since: Long): List<CheckListEntity>

    @Query("SELECT * FROM checklist_items WHERE id = :id")
    suspend fun getItemById(id: String): CheckListItemEntity?

    @Query("SELECT * FROM checklist_items WHERE updatedAt > :since")
    suspend fun getItemsChangedSince(since: Long): List<CheckListItemEntity>

    @Query("UPDATE checklists SET deleted = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun tombstoneList(id: Int, updatedAt: Long): Int
}