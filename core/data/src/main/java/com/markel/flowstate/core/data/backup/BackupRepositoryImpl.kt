package com.markel.flowstate.core.data.backup

import com.markel.flowstate.core.data.local.CategoryDao
import com.markel.flowstate.core.data.local.CategoryEntity
import com.markel.flowstate.core.data.local.CheckListDao
import com.markel.flowstate.core.data.local.CheckListEntity
import com.markel.flowstate.core.data.local.HabitDao
import com.markel.flowstate.core.data.local.IdeaDao
import com.markel.flowstate.core.data.local.IdeaEntity
import com.markel.flowstate.core.data.local.TaskDao
import com.markel.flowstate.core.data.local.TaskEntity
import com.markel.flowstate.core.domain.Category
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import javax.inject.Inject

class BackupRepositoryImpl @Inject constructor(
    private val taskDao: TaskDao,
    private val ideaDao: IdeaDao,
    private val checkListDao: CheckListDao,
    private val habitDao: HabitDao,
    private val categoryDao: CategoryDao
) : BackupRepository {

    /** Lenient parser — ignores unknown keys so older backups still load. */
    private val lenientJson = Json { ignoreUnknownKeys = true }

    /** Pretty-printed serializer for export files. */
    private val exportJson = Json { prettyPrint = true }

    // ── Export ────────────────────────────────────────────────────────

    override suspend fun exportToJson(): String = withContext(Dispatchers.IO) {
        val tasksWithSubTasks = taskDao.getAllTasksOnce()
        val allListsWithItems = checkListDao.getAllListsOnce()
        val categories = categoryDao.getAllCategoriesOnce()
        val habitsWithEntries = habitDao.getAllHabitsOnce()

        // Cross-reference maps: local Int id → syncId, so the export (and
        // any sync payload built from it) can be resolved on another
        // device where the Int ids mean nothing.
        val categorySyncIds = categories.associate { it.id to it.syncId.takeIf { s -> s.isNotBlank() } }
        val taskSyncIds = tasksWithSubTasks.associate { it.task.id to it.task.syncId.takeIf { s -> s.isNotBlank() } }
        val listSyncIds = allListsWithItems.associate { it.list.id to it.list.syncId.takeIf { s -> s.isNotBlank() } }
        val habitSyncIds = habitsWithEntries.associate { it.habit.id to it.habit.syncId.takeIf { s -> s.isNotBlank() } }

        val export = FlowStateExport(
            tasks = tasksWithSubTasks.map {
                it.task.toSchema(categorySyncId = it.task.categoryId?.let { id -> categorySyncIds[id] })
            },
            subTasks = tasksWithSubTasks.flatMap { tw ->
                tw.subTasks.filter { !it.deleted }
                    .map { s -> s.toSchema(taskSyncId = taskSyncIds[s.taskId]) }
            },
            ideas = ideaDao.getAllIdeasOnce().map {
                it.toSchema(categorySyncId = it.categoryId?.let { id -> categorySyncIds[id] })
            },
            checkLists = allListsWithItems.map {
                it.list.toSchema(categorySyncId = it.list.categoryId?.let { id -> categorySyncIds[id] })
            },
            checkListItems = allListsWithItems.flatMap { lw ->
                lw.items.filter { !it.deleted }
                    .map { i -> i.toSchema(listSyncId = listSyncIds[i.listId]) }
            },
            habits = habitsWithEntries.map { it.habit.toSchema() },
            habitEntries = habitDao.getAllEntriesOnce().map {
                it.toSchema(habitSyncId = habitSyncIds[it.habitId])
            },
            habitNumericEntries = habitDao.getAllNumericEntriesOnce().map {
                it.toSchema(habitSyncId = habitSyncIds[it.habitId])
            },
            categories = categories.map { it.toSchema() }
        )

        exportJson.encodeToString(FlowStateExport.serializer(), export)
    }

    // ── Restore ───────────────────────────────────────────────────────

    override suspend fun restoreFromJson(json: String): RestoreResult =
        withContext(Dispatchers.IO) {
            try {
                val data = lenientJson.decodeFromString<FlowStateExport>(json)

                if (data.schemaVersion > FlowStateExport.CURRENT_SCHEMA_VERSION) {
                    return@withContext RestoreResult.Error(RestoreErrorType.SCHEMA_MISMATCH)
                }

                // ── Category ID remapping ─────────────────────────────
                // Resolution order per category: syncId (v22+ backups) →
                // name (legacy behaviour) → create a new local row.
                val existingCategories = categoryDao.getAllCategoriesOnce()
                val existingByName = existingCategories.associateBy { it.name.lowercase() }

                val categoryIdRemap = mutableMapOf<Int?, Int?>()
                categoryIdRemap[null] = Category.GENERAL_ID // Old backups with null categoryId → General (id=1)
                val categorySyncIdRemap = mutableMapOf<String, Int>()

                data.categories.forEach { schema ->
                    val bySyncId = schema.syncId?.let { categoryDao.getCategoryBySyncId(it) }
                    val targetId = bySyncId?.id
                        ?: existingByName[schema.name.lowercase()]?.id
                        ?: categoryDao.upsertCategory(
                            schema.toEntity().copy(id = 0)
                        ).toInt()
                    categoryIdRemap[schema.id] = targetId
                    schema.syncId?.let { categorySyncIdRemap[it] = targetId }
                }

                fun resolveCategoryId(schemaCategoryId: Int?, schemaCategorySyncId: String?): Int? =
                    schemaCategorySyncId?.let { categorySyncIdRemap[it] }
                        ?: categoryIdRemap[schemaCategoryId]
                        ?: Category.GENERAL_ID

                // ── Tasks (parents of subTasks) ───────────────────────
                // With a syncId, the local row is found/created by syncId
                // and the schema's Int id is treated as foreign: a remap
                // is recorded for subTask resolution. Without one (legacy
                // backup) the historical behaviour is kept verbatim.
                val taskIdRemap = mutableMapOf<Int, Int>()
                val taskSyncIdRemap = mutableMapOf<String, Int>()
                data.tasks.forEach { schema ->
                    if (schema.syncId != null) {
                        val local = taskDao.getTaskBySyncId(schema.syncId)
                        if (schema.deleted) {
                            local?.let { taskDao.tombstoneTask(it.id, schema.updatedAt) }
                            return@forEach
                        }
                        val entity = schema.toEntity().copy(
                            id = local?.id ?: 0,
                            categoryId = resolveCategoryId(schema.categoryId, schema.categorySyncId)
                        )
                        val newId = taskDao.upsertTaskEntity(entity)
                        val localId = if (entity.id != 0) entity.id else newId.toInt()
                        taskIdRemap[schema.id] = localId
                        taskSyncIdRemap[schema.syncId] = localId
                    } else {
                        taskDao.upsertTaskEntity(
                            schema.toEntity()
                                .withRemappedCategory(categoryIdRemap, schema.categorySyncId, categorySyncIdRemap)
                        )
                        taskIdRemap[schema.id] = schema.id
                    }
                }

                if (data.subTasks.isNotEmpty()) {
                    val subTasks = data.subTasks.mapNotNull { schema ->
                        val resolvedTaskId = schema.taskSyncId?.let { taskSyncIdRemap[it] }
                            ?: taskIdRemap[schema.taskId]
                            ?: schema.taskId.takeIf { schema.taskSyncId == null }
                            ?: return@mapNotNull null
                        schema.toEntity().copy(taskId = resolvedTaskId)
                    }
                    if (subTasks.isNotEmpty()) taskDao.insertSubTasks(subTasks)
                }

                // ── Ideas ─────────────────────────────────────────────
                data.ideas.forEach { schema ->
                    if (schema.syncId != null) {
                        val local = ideaDao.getIdeaBySyncId(schema.syncId)
                        if (schema.deleted) {
                            local?.let { ideaDao.tombstoneIdea(it.id, schema.updatedAt) }
                            return@forEach
                        }
                        ideaDao.upsertIdea(
                            schema.toEntity().copy(
                                id = local?.id ?: 0,
                                categoryId = resolveCategoryId(schema.categoryId, schema.categorySyncId)
                            )
                        )
                    } else {
                        ideaDao.upsertIdea(
                            schema.toEntity()
                                .withRemappedCategory(categoryIdRemap, schema.categorySyncId, categorySyncIdRemap)
                        )
                    }
                }

                // ── CheckLists (parents of checkListItems) ────────────
                val listIdRemap = mutableMapOf<Int, Int>()
                val listSyncIdRemap = mutableMapOf<String, Int>()
                data.checkLists.forEach { schema ->
                    if (schema.syncId != null) {
                        val local = checkListDao.getListBySyncId(schema.syncId)
                        if (schema.deleted) {
                            local?.let { checkListDao.tombstoneList(it.id, schema.updatedAt) }
                            return@forEach
                        }
                        val entity = schema.toEntity().copy(
                            id = local?.id ?: 0,
                            categoryId = resolveCategoryId(schema.categoryId, schema.categorySyncId)
                        )
                        val newId = checkListDao.upsertListEntity(entity)
                        val localId = if (entity.id != 0) entity.id else newId.toInt()
                        listIdRemap[schema.id] = localId
                        listSyncIdRemap[schema.syncId] = localId
                    } else {
                        checkListDao.upsertListEntity(
                            schema.toEntity()
                                .withRemappedCategory(categoryIdRemap, schema.categorySyncId, categorySyncIdRemap)
                        )
                        listIdRemap[schema.id] = schema.id
                    }
                }

                if (data.checkListItems.isNotEmpty()) {
                    val items = data.checkListItems.mapNotNull { schema ->
                        val resolvedListId = schema.listSyncId?.let { listSyncIdRemap[it] }
                            ?: listIdRemap[schema.listId]
                            ?: schema.listId.takeIf { schema.listSyncId == null }
                            ?: return@mapNotNull null
                        schema.toEntity().copy(listId = resolvedListId)
                    }
                    if (items.isNotEmpty()) checkListDao.insertListItems(items)
                }

                // ── Habits (parents of habit entries) ─────────────────
                val habitIdRemap = mutableMapOf<Int, Int>()
                val habitSyncIdRemap = mutableMapOf<String, Int>()
                data.habits.forEach { schema ->
                    if (schema.syncId != null) {
                        val local = habitDao.getHabitBySyncId(schema.syncId)
                        if (schema.deleted) {
                            local?.let { habitDao.tombstoneHabit(it.id, schema.updatedAt) }
                            return@forEach
                        }
                        val entity = schema.toEntity().copy(id = local?.id ?: 0)
                        // insertHabit uses REPLACE on the PK; for a new
                        // row Room returns the generated id.
                        val newId = habitDao.insertHabit(entity)
                        val localId = if (entity.id != 0) entity.id else newId.toInt()
                        habitIdRemap[schema.id] = localId
                        habitSyncIdRemap[schema.syncId] = localId
                    } else {
                        habitDao.insertHabit(schema.toEntity())
                        habitIdRemap[schema.id] = schema.id
                    }
                }

                data.habitEntries.forEach { schema ->
                    val resolvedHabitId = schema.habitSyncId?.let { habitSyncIdRemap[it] }
                        ?: habitIdRemap[schema.habitId]
                        ?: schema.habitId.takeIf { schema.habitSyncId == null }
                        ?: return@forEach
                    habitDao.insertEntry(schema.toEntity().copy(habitId = resolvedHabitId))
                }
                data.habitNumericEntries.forEach { schema ->
                    val resolvedHabitId = schema.habitSyncId?.let { habitSyncIdRemap[it] }
                        ?: habitIdRemap[schema.habitId]
                        ?: schema.habitId.takeIf { schema.habitSyncId == null }
                        ?: return@forEach
                    habitDao.upsertNumericEntry(schema.toEntity().copy(habitId = resolvedHabitId))
                }

                RestoreResult.Success
            } catch (e: IllegalArgumentException) {
                RestoreResult.Error(RestoreErrorType.INVALID_FILE)
            } catch (e: Exception) {
                RestoreResult.Error(RestoreErrorType.UNKNOWN)
            }
        }
}

// ── Remap helpers ──────────────────────────────────────────────────────

/**
 * Rewrites the [categoryId] using the syncId remap first (v22 backups),
 * then the legacy Int-id remap. Falls back to [Category.GENERAL_ID].
 */
private fun TaskEntity.withRemappedCategory(
    remap: Map<Int?, Int?>,
    categorySyncId: String? = null,
    syncRemap: Map<String, Int> = emptyMap()
): TaskEntity = copy(
    categoryId = categorySyncId?.let { syncRemap[it] } ?: remap[categoryId] ?: Category.GENERAL_ID
)

/** Same as above for [IdeaEntity]. */
private fun IdeaEntity.withRemappedCategory(
    remap: Map<Int?, Int?>,
    categorySyncId: String? = null,
    syncRemap: Map<String, Int> = emptyMap()
): IdeaEntity = copy(
    categoryId = categorySyncId?.let { syncRemap[it] } ?: remap[categoryId] ?: Category.GENERAL_ID
)

/** Same as above for [CheckListEntity]. */
private fun CheckListEntity.withRemappedCategory(
    remap: Map<Int?, Int?>,
    categorySyncId: String? = null,
    syncRemap: Map<String, Int> = emptyMap()
): CheckListEntity = copy(
    categoryId = categorySyncId?.let { syncRemap[it] } ?: remap[categoryId] ?: Category.GENERAL_ID
)
