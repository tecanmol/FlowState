package com.markel.flowstate.core.data.sync

import com.markel.flowstate.core.data.backup.FlowStateExport
import com.markel.flowstate.core.data.backup.toEntity
import com.markel.flowstate.core.data.backup.toSchema
import com.markel.flowstate.core.data.local.CategoryDao
import com.markel.flowstate.core.data.local.CheckListDao
import com.markel.flowstate.core.data.local.HabitDao
import com.markel.flowstate.core.data.local.IdeaDao
import com.markel.flowstate.core.data.local.TaskDao
import com.markel.flowstate.core.domain.Category
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import javax.inject.Inject
import javax.inject.Singleton

/** Outcome of one sync cycle, surfaced to the Settings UI. */
sealed interface SyncResult {
    data class Success(val pushed: Int, val pulled: Int, val serverTime: Long) : SyncResult
    data object NotConfigured : SyncResult
    data class Failure(val message: String) : SyncResult
}

/**
 * Two-way sync against the FlowState sync service (Phase 1 backend).
 *
 * One cycle is push-then-pull:
 *  1. **Push** — every local row with `updatedAt > lastPushWatermark`
 *     (device clock), including tombstones, is sent as a
 *     `FlowStateExport`-shaped payload. Parent rows additionally carry
 *     their children's `*SyncId` cross-references so the receiving side
 *     can resolve parents without trusting local Int ids.
 *  2. **Pull** — `GET /sync/pull?since=<lastCursor>` (server clock)
 *     returns everything newer, tombstones included. Each entity is
 *     applied with last-write-wins on `updatedAt`: an incoming row only
 *     replaces the local one when `incoming.updatedAt >= local.updatedAt`.
 *     `*SyncId` references are resolved to local Int ids, creating the
 *     parent first when the payload carries it (parents are applied
 *     before children).
 *
 * The push watermark (device time) and the pull cursor (server time) are
 * stored separately — mixing the two clocks in one value would silently
 * drop changes.
 */
@Singleton
class SyncRepository @Inject constructor(
    private val taskDao: TaskDao,
    private val ideaDao: IdeaDao,
    private val checkListDao: CheckListDao,
    private val habitDao: HabitDao,
    private val categoryDao: CategoryDao,
    private val preferences: SyncPreferences,
    private val httpClient: SyncHttpClient
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun syncNow(): SyncResult {
        val baseUrl = preferences.currentServerUrl()
        val token = preferences.currentToken()
        if (baseUrl.isBlank() || token.isBlank()) {
            preferences.saveStatus("Not configured")
            return SyncResult.NotConfigured
        }
        return try {
            // ── Push ──────────────────────────────────────────────────
            val pushStartedAt = System.currentTimeMillis()
            val watermark = preferences.currentPushWatermark()
            val payload = buildPushPayload(watermark)
            val pushedCount = payload.countEntities()
            if (pushedCount > 0) {
                val body = buildJsonObject { put("entities", payload.toEntitiesElement()) }.toString()
                val response = httpClient.push(baseUrl, token, body)
                if (!response.isSuccessful) {
                    return fail("Push failed: HTTP ${response.code} ${response.body.take(200)}")
                }
            }

            // ── Pull ──────────────────────────────────────────────────
            val cursor = preferences.currentCursor()
            val pullResponse = httpClient.pull(baseUrl, token, cursor)
            if (!pullResponse.isSuccessful) {
                return fail("Pull failed: HTTP ${pullResponse.code} ${pullResponse.body.take(200)}")
            }
            val pullRoot = json.parseToJsonElement(pullResponse.body).jsonObject
            val serverTime = pullRoot["serverTime"]?.jsonPrimitive?.longOrNull ?: cursor
            val pulled = json.decodeFromString<FlowStateExport>(pullResponse.body)
            val applied = applyPulled(pulled)

            preferences.saveProgress(cursor = serverTime, pushWatermark = pushStartedAt)
            SyncResult.Success(pushed = pushedCount, pulled = applied, serverTime = serverTime)
        } catch (e: SyncTransportException) {
            fail(e.message ?: "Network error")
        } catch (e: Exception) {
            fail(e.message ?: "Unknown sync error")
        }
    }

    private suspend fun fail(message: String): SyncResult.Failure {
        preferences.saveStatus(message)
        return SyncResult.Failure(message)
    }

    // ── Push payload ──────────────────────────────────────────────────

    private suspend fun buildPushPayload(since: Long): FlowStateExport {
        val categories = categoryDao.getCategoriesChangedSince(since)
        val tasks = taskDao.getTasksChangedSince(since)
        val subTasks = taskDao.getSubTasksChangedSince(since)
        val ideas = ideaDao.getIdeasChangedSince(since)
        val lists = checkListDao.getListsChangedSince(since)
        val items = checkListDao.getItemsChangedSince(since)
        val habits = habitDao.getHabitsChangedSince(since)
        val entries = habitDao.getEntriesChangedSince(since)
        val numericEntries = habitDao.getNumericEntriesChangedSince(since)

        // Cross-reference maps cover ALL rows (changed + unchanged), so a
        // changed child can always name its parent's syncId.
        val categorySyncIds = (categoryDao.getAllCategoriesOnce() + categories)
            .associate { it.id to it.syncId.takeIf { s -> s.isNotBlank() } }
        val taskSyncIds = (taskDao.getAllTasksOnce().map { it.task } + tasks)
            .associate { it.id to it.syncId.takeIf { s -> s.isNotBlank() } }
        val listSyncIds = (checkListDao.getAllListsOnce().map { it.list } + lists)
            .associate { it.id to it.syncId.takeIf { s -> s.isNotBlank() } }
        val habitSyncIds = (habitDao.getAllHabitsOnce().map { it.habit } + habits)
            .associate { it.id to it.syncId.takeIf { s -> s.isNotBlank() } }

        return FlowStateExport(
            tasks = tasks.map { it.toSchema(categorySyncId = it.categoryId?.let { id -> categorySyncIds[id] }) },
            subTasks = subTasks.map { it.toSchema(taskSyncId = taskSyncIds[it.taskId]) },
            ideas = ideas.map { it.toSchema(categorySyncId = it.categoryId?.let { id -> categorySyncIds[id] }) },
            checkLists = lists.map { it.toSchema(categorySyncId = it.categoryId?.let { id -> categorySyncIds[id] }) },
            checkListItems = items.map { it.toSchema(listSyncId = listSyncIds[it.listId]) },
            habits = habits.map { it.toSchema() },
            habitEntries = entries.map { it.toSchema(habitSyncId = habitSyncIds[it.habitId]) },
            habitNumericEntries = numericEntries.map { it.toSchema(habitSyncId = habitSyncIds[it.habitId]) },
            categories = categories.map { it.toSchema() }
        )
    }

    private fun FlowStateExport.countEntities(): Int =
        tasks.size + subTasks.size + ideas.size + checkLists.size + checkListItems.size +
            habits.size + habitEntries.size + habitNumericEntries.size + categories.size

    /** Serializes as the bare entity-groups object the server expects. */
    private fun FlowStateExport.toEntitiesElement(): JsonObject {
        val root = json.encodeToJsonElement(FlowStateExport.serializer(), this).jsonObject
        return JsonObject(root.filterKeys { it != "schemaVersion" && it != "exportTimestamp" })
    }

    // ── Pull application (last-write-wins) ────────────────────────────

    /** Applies a pulled export; returns how many entities were applied. */
    private suspend fun applyPulled(data: FlowStateExport): Int {
        var applied = 0

        // Categories first — tasks/ideas/lists reference them.
        for (schema in data.categories) {
            val syncId = schema.syncId ?: continue
            val local = categoryDao.getCategoryBySyncId(syncId)
            if (local != null && schema.updatedAt < local.updatedAt) continue
            if (schema.deleted) {
                local?.let { categoryDao.tombstoneCategory(it.id, schema.updatedAt) }
            } else {
                categoryDao.upsertCategory(schema.toEntity().copy(id = local?.id ?: 0))
            }
            applied++
        }

        // Tasks — subtasks resolve through taskSyncId afterwards.
        for (schema in data.tasks) {
            val syncId = schema.syncId ?: continue
            val local = taskDao.getTaskBySyncId(syncId)
            if (local != null && schema.updatedAt < local.updatedAt) continue
            if (schema.deleted) {
                local?.let { taskDao.tombstoneTask(it.id, schema.updatedAt) }
            } else {
                taskDao.upsertTaskEntity(
                    schema.toEntity().copy(
                        id = local?.id ?: 0,
                        categoryId = resolveCategoryId(schema.categorySyncId, schema.categoryId)
                    )
                )
            }
            applied++
        }

        for (schema in data.subTasks) {
            val parentId = schema.taskSyncId?.let { taskDao.getTaskBySyncId(it)?.id }
                ?: continue // parent unknown locally and not in this payload
            val local = taskDao.getSubTaskById(schema.id)
            if (local != null && schema.updatedAt < local.updatedAt) continue
            taskDao.insertSubTasks(listOf(schema.toEntity().copy(taskId = parentId)))
            applied++
        }

        for (schema in data.ideas) {
            val syncId = schema.syncId ?: continue
            val local = ideaDao.getIdeaBySyncId(syncId)
            if (local != null && schema.updatedAt < local.updatedAt) continue
            if (schema.deleted) {
                local?.let { ideaDao.tombstoneIdea(it.id, schema.updatedAt) }
            } else {
                ideaDao.upsertIdea(
                    schema.toEntity().copy(
                        id = local?.id ?: 0,
                        categoryId = resolveCategoryId(schema.categorySyncId, schema.categoryId)
                    )
                )
            }
            applied++
        }

        for (schema in data.checkLists) {
            val syncId = schema.syncId ?: continue
            val local = checkListDao.getListBySyncId(syncId)
            if (local != null && schema.updatedAt < local.updatedAt) continue
            if (schema.deleted) {
                local?.let { checkListDao.tombstoneList(it.id, schema.updatedAt) }
            } else {
                checkListDao.upsertListEntity(
                    schema.toEntity().copy(
                        id = local?.id ?: 0,
                        categoryId = resolveCategoryId(schema.categorySyncId, schema.categoryId)
                    )
                )
            }
            applied++
        }

        for (schema in data.checkListItems) {
            val parentId = schema.listSyncId?.let { checkListDao.getListBySyncId(it)?.id }
                ?: continue
            val local = checkListDao.getItemById(schema.id)
            if (local != null && schema.updatedAt < local.updatedAt) continue
            checkListDao.insertListItems(listOf(schema.toEntity().copy(listId = parentId)))
            applied++
        }

        for (schema in data.habits) {
            val syncId = schema.syncId ?: continue
            val local = habitDao.getHabitBySyncId(syncId)
            if (local != null && schema.updatedAt < local.updatedAt) continue
            if (schema.deleted) {
                local?.let { habitDao.tombstoneHabit(it.id, schema.updatedAt) }
            } else {
                habitDao.insertHabit(schema.toEntity().copy(id = local?.id ?: 0))
            }
            applied++
        }

        // Boolean habit entries are append-only: insert if absent, never
        // update. A tombstone removes the matching day's entry.
        for (schema in data.habitEntries) {
            val habitId = schema.habitSyncId?.let { habitDao.getHabitBySyncId(it)?.id }
                ?: continue
            if (schema.deleted) {
                habitDao.tombstoneEntry(habitId, schema.completedAt, schema.updatedAt)
            } else if (habitDao.getEntry(habitId, schema.completedAt) == null) {
                habitDao.insertEntry(schema.toEntity().copy(id = 0, habitId = habitId))
            }
            applied++
        }

        // Numeric entries are mutable per-day values: LWW by (habit, day).
        for (schema in data.habitNumericEntries) {
            val habitId = schema.habitSyncId?.let { habitDao.getHabitBySyncId(it)?.id }
                ?: continue
            val local = habitDao.getNumericEntryAny(habitId, schema.epochDay)
            if (local != null && schema.updatedAt < local.updatedAt) continue
            habitDao.upsertNumericEntry(schema.toEntity().copy(habitId = habitId))
            applied++
        }

        return applied
    }

    /**
     * Resolves a pulled row's category: prefer the syncId (Int ids from
     * another device are meaningless); fall back to the Int id only when
     * it exists locally, else the built-in General category.
     */
    private suspend fun resolveCategoryId(categorySyncId: String?, categoryId: Int?): Int {
        if (categorySyncId != null) {
            categoryDao.getCategoryBySyncId(categorySyncId)?.let { return it.id }
            return Category.GENERAL_ID
        }
        if (categoryId != null) {
            categoryDao.getAllCategoriesOnce().firstOrNull { it.id == categoryId }?.let { return it.id }
        }
        return Category.GENERAL_ID
    }
}
