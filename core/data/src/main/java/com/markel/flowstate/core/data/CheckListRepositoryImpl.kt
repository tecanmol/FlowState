package com.markel.flowstate.core.data

import com.markel.flowstate.core.data.local.CheckListDao
import com.markel.flowstate.core.data.local.CheckListEntity
import com.markel.flowstate.core.data.local.CheckListItemEntity
import com.markel.flowstate.core.data.local.CheckListWithItems
import com.markel.flowstate.core.domain.Category
import com.markel.flowstate.core.domain.CheckList
import com.markel.flowstate.core.domain.CheckListItem
import com.markel.flowstate.core.domain.CheckListRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

class CheckListRepositoryImpl @Inject constructor(
    private val checkListDao: CheckListDao
) : CheckListRepository {
    override fun getLists(): Flow<List<CheckList>> =
        checkListDao.getListsWithItems().map { list -> list.map { it.toDomain() } }

    override suspend fun upsertList(list: CheckList): Int {
        val now = System.currentTimeMillis()
        val existing = if (list.id != 0) checkListDao.getListEntityById(list.id) else null
        val entity = list.toEntity().copy(
            syncId = existing?.syncId?.takeIf { it.isNotBlank() }
                ?: java.util.UUID.randomUUID().toString(),
            updatedAt = now
        )
        return checkListDao.upsertFullList(entity, list.items.map { it.toEntity(list.id).copy(updatedAt = now) })
    }

    /** Tombstone instead of a hard delete, so the deletion syncs. */
    override suspend fun deleteList(list: CheckList) {
        val now = System.currentTimeMillis()
        checkListDao.tombstoneItemsByListId(list.id, now)
        checkListDao.tombstoneList(list.id, now)
    }

    override suspend fun updateCheckListsOrder(lists: List<CheckList>) {
        val now = System.currentTimeMillis()
        checkListDao.updateCheckLists(lists.map { list ->
            val existing = if (list.id != 0) checkListDao.getListEntityById(list.id) else null
            list.toEntity().copy(syncId = existing?.syncId ?: "", updatedAt = now)
        })
    }

    // Mappers
    private fun CheckListWithItems.toDomain() = CheckList(
        id = list.id,
        title = list.title,
        color = list.color,
        position = list.position,
        items = items.filter { !it.deleted }.map { CheckListItem(it.id, it.text, it.isDone, it.position) },
        categoryId = list.categoryId ?: Category.GENERAL_ID
    )
    private fun CheckList.toEntity() = CheckListEntity(
        id = id, title = title, color = color, position = position, categoryId = categoryId
    )
    private fun CheckListItem.toEntity(listId: Int) = CheckListItemEntity(
        id = id, listId = listId, text = text, isDone = isDone, position = position
    )
}