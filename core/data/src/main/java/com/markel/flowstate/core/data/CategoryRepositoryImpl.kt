package com.markel.flowstate.core.data

import com.markel.flowstate.core.data.local.CategoryDao
import com.markel.flowstate.core.data.local.CategoryEntity
import com.markel.flowstate.core.domain.Category
import com.markel.flowstate.core.domain.CategoryRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject

class CategoryRepositoryImpl @Inject constructor(
    private val categoryDao: CategoryDao
) : CategoryRepository {

    override fun getCategories(): Flow<List<Category>> =
        categoryDao.getCategories().map { entities -> entities.map { it.toDomain() } }

    override suspend fun getCategoryById(id: Int): Category? =
        categoryDao.getCategoryById(id)?.toDomain()

    override suspend fun upsertCategory(category: Category): Long {
        val existing = categoryDao.getAllCategoriesOnce().firstOrNull { it.id == category.id }
        return categoryDao.upsertCategory(
            category.toEntity().copy(
                syncId = existing?.syncId?.takeIf { it.isNotBlank() }
                    ?: java.util.UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** Tombstone instead of a hard delete, so the deletion syncs. */
    override suspend fun deleteCategory(id: Int) {
        categoryDao.tombstoneCategory(id, System.currentTimeMillis())
    }

    override suspend fun updateCategoriesOrder(categories: List<Category>) {
        val now = System.currentTimeMillis()
        val existingById = categoryDao.getAllCategoriesOnce().associateBy { it.id }
        categoryDao.updateCategories(categories.map { category ->
            category.toEntity().copy(syncId = existingById[category.id]?.syncId ?: "", updatedAt = now)
        })
    }

    override suspend fun moveItemsToGeneral(categoryId: Int) {
        categoryDao.moveTasksToGeneral(categoryId)
        categoryDao.moveIdeasToGeneral(categoryId)
        categoryDao.moveCheckListsToGeneral(categoryId)
    }

    override suspend fun deleteItemsInCategory(categoryId: Int) {
        categoryDao.deleteTasksInCategory(categoryId)
        categoryDao.deleteIdeasInCategory(categoryId)
        categoryDao.deleteCheckListsInCategory(categoryId)
    }

    override suspend fun createCategory(name: String): Long {
        val trimmed = name.trim()
        if (trimmed.isBlank()) return -1L
        // "General" is a reserved name — it would be confusing to have a user
        // category with the same display name as the built-in General tab.
        if (trimmed.equals("General", ignoreCase = true)) return -1L

        val currentList = getCategories().first()
        val maxPosition = currentList.maxOfOrNull { it.position } ?: -1
        return upsertCategory(Category(name = trimmed, position = maxPosition + 1))
    }

    override suspend fun reorderCategories(categories: List<Category>) {
        val reordered = categories.mapIndexed { index, category ->
            category.copy(position = index)
        }
        updateCategoriesOrder(reordered)
    }

    // Mappers
    private fun CategoryEntity.toDomain() = Category(id, name, position)
    private fun Category.toEntity() = CategoryEntity(
        id = id, name = name, position = position
    )
}