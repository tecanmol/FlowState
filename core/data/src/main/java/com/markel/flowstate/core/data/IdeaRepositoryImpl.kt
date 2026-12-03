package com.markel.flowstate.core.data

import com.markel.flowstate.core.data.local.IdeaDao
import com.markel.flowstate.core.data.local.IdeaEntity
import com.markel.flowstate.core.domain.Category
import com.markel.flowstate.core.domain.Idea
import com.markel.flowstate.core.domain.IdeaRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import javax.inject.Inject

class IdeaRepositoryImpl @Inject constructor(
    private val ideaDao: IdeaDao
) : IdeaRepository {
    override fun getIdeas(): Flow<List<Idea>> =
        ideaDao.getIdeas().map { entities -> entities.map { it.toDomain() } }

    override suspend fun upsertIdea(idea: Idea): Long {
        val existing = if (idea.id != 0) ideaDao.getAllIdeasOnce().firstOrNull { it.id == idea.id } else null
        return ideaDao.upsertIdea(
            idea.toEntity().copy(
                syncId = existing?.syncId?.takeIf { it.isNotBlank() }
                    ?: java.util.UUID.randomUUID().toString(),
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    /** Tombstone instead of a hard delete, so the deletion syncs. */
    override suspend fun deleteIdea(idea: Idea) {
        ideaDao.tombstoneIdea(idea.id, System.currentTimeMillis())
    }

    override suspend fun getIdeaById(id: Int): Idea? {
        return ideaDao.getIdeaById(id)?.toDomain()
    }

    override suspend fun updateIdeasOrder(ideas: List<Idea>) {
        val now = System.currentTimeMillis()
        val existingById = ideaDao.getAllIdeasOnce().associateBy { it.id }
        ideaDao.updateIdeas(ideas.map { idea ->
            idea.toEntity().copy(syncId = existingById[idea.id]?.syncId ?: "", updatedAt = now)
        })
    }

    // Mappers
    private fun IdeaEntity.toDomain() = Idea(id, title, content, createdAt, color, position, categoryId ?: Category.GENERAL_ID)
    private fun Idea.toEntity() = IdeaEntity(
        id = id, title = title, content = content, createdAt = createdAt,
        color = color, position = position, categoryId = categoryId
    )
}