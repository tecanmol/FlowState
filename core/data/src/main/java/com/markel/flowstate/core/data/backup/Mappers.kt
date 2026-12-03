package com.markel.flowstate.core.data.backup

import com.markel.flowstate.core.data.local.*

private val habitConverters = HabitConverters()

/**
 * Entity ↔ backup/sync schema mappers.
 *
 * Sync fields (v22): entities carry `syncId` as a non-blank UUID once they
 * have been created through a repository; the schema represents a missing
 * syncId as null (older backups have none at all). Cross-reference fields
 * (`categorySyncId`, `taskSyncId`, `listSyncId`, `habitSyncId`) are NOT
 * stored on the entities — they are supplied by the caller (backup export
 * / sync push) which has the parent rows at hand, and consumed on
 * restore / sync pull to resolve a remote parent syncId to a local Int id.
 */

// ── Task ──────────────────────────────────────────────────────────────

fun TaskEntity.toSchema(categorySyncId: String? = null) = TaskSchema(
    id = id,
    title = title,
    description = description,
    isDone = isDone,
    position = position,
    priority = priority,
    dueDate = dueDate,
    completedAt = completedAt,
    reminderTime = reminderTime,
    categoryId = categoryId,
    syncId = syncId.takeIf { it.isNotBlank() },
    categorySyncId = categorySyncId,
    updatedAt = updatedAt,
    deleted = deleted
)

fun TaskSchema.toEntity() = TaskEntity(
    id = id,
    title = title,
    description = description,
    isDone = isDone,
    position = position,
    priority = priority,
    dueDate = dueDate,
    completedAt = completedAt,
    reminderTime = reminderTime,
    categoryId = categoryId,
    syncId = syncId ?: "",
    updatedAt = updatedAt,
    deleted = deleted
)

// ── SubTask ───────────────────────────────────────────────────────────

fun SubTaskEntity.toSchema(taskSyncId: String? = null) = SubTaskSchema(
    id = id,
    taskId = taskId,
    title = title,
    description = description,
    isDone = isDone,
    priority = priority,
    dueDate = dueDate,
    position = position,
    completedAt = completedAt,
    reminderTime = reminderTime,
    taskSyncId = taskSyncId,
    updatedAt = updatedAt,
    deleted = deleted
)

fun SubTaskSchema.toEntity() = SubTaskEntity(
    id = id,
    taskId = taskId,
    title = title,
    description = description,
    isDone = isDone,
    priority = priority,
    dueDate = dueDate,
    position = position,
    completedAt = completedAt,
    reminderTime = reminderTime,
    updatedAt = updatedAt,
    deleted = deleted
)

// ── Idea ──────────────────────────────────────────────────────────────

fun IdeaEntity.toSchema(categorySyncId: String? = null) = IdeaSchema(
    id = id,
    title = title,
    content = content,
    createdAt = createdAt,
    color = color,
    position = position,
    categoryId = categoryId,
    syncId = syncId.takeIf { it.isNotBlank() },
    categorySyncId = categorySyncId,
    updatedAt = updatedAt,
    deleted = deleted
)

fun IdeaSchema.toEntity() = IdeaEntity(
    id = id,
    title = title,
    content = content,
    createdAt = createdAt,
    color = color,
    position = position,
    categoryId = categoryId,
    syncId = syncId ?: "",
    updatedAt = updatedAt,
    deleted = deleted
)

// ── Checklist ─────────────────────────────────────────────────────────

fun CheckListEntity.toSchema(categorySyncId: String? = null) = CheckListSchema(
    id = id,
    title = title,
    color = color,
    position = position,
    categoryId = categoryId,
    syncId = syncId.takeIf { it.isNotBlank() },
    categorySyncId = categorySyncId,
    updatedAt = updatedAt,
    deleted = deleted
)

fun CheckListSchema.toEntity() = CheckListEntity(
    id = id,
    title = title,
    color = color,
    position = position,
    categoryId = categoryId,
    syncId = syncId ?: "",
    updatedAt = updatedAt,
    deleted = deleted
)

fun CheckListItemEntity.toSchema(listSyncId: String? = null) = CheckListItemSchema(
    id = id,
    listId = listId,
    text = text,
    isDone = isDone,
    position = position,
    listSyncId = listSyncId,
    updatedAt = updatedAt,
    deleted = deleted
)

fun CheckListItemSchema.toEntity() = CheckListItemEntity(
    id = id,
    listId = listId,
    text = text,
    isDone = isDone,
    position = position,
    updatedAt = updatedAt,
    deleted = deleted
)

// ── Habit ─────────────────────────────────────────────────────────────

fun HabitEntity.toSchema() = HabitSchema(
    id = id,
    name = name,
    iconName = iconName,
    colorArgb = colorArgb,
    createdAt = createdAt,
    habitType = habitType,
    unit = unit,
    targetValue = targetValue,
    step = step,
    position = position,
    scheduledDays = habitConverters.fromScheduledDays(scheduledDays),
    syncId = syncId.takeIf { it.isNotBlank() },
    updatedAt = updatedAt,
    deleted = deleted
)

fun HabitSchema.toEntity() = HabitEntity(
    id = id,
    name = name,
    iconName = iconName,
    colorArgb = colorArgb,
    createdAt = createdAt,
    habitType = habitType,
    unit = unit,
    targetValue = targetValue,
    step = step,
    position = position,
    scheduledDays = habitConverters.toScheduledDays(scheduledDays),
    syncId = syncId ?: "",
    updatedAt = updatedAt,
    deleted = deleted
)

fun HabitEntryEntity.toSchema(habitSyncId: String? = null) = HabitEntrySchema(
    id = id,
    habitId = habitId,
    completedAt = completedAt,
    habitSyncId = habitSyncId,
    updatedAt = updatedAt,
    deleted = deleted
)

fun HabitEntrySchema.toEntity() = HabitEntryEntity(
    id = id,
    habitId = habitId,
    completedAt = completedAt,
    updatedAt = updatedAt,
    deleted = deleted
)

fun HabitNumericEntryEntity.toSchema(habitSyncId: String? = null) = HabitNumericEntrySchema(
    habitId = habitId,
    epochDay = epochDay,
    value = value,
    habitSyncId = habitSyncId,
    updatedAt = updatedAt,
    deleted = deleted
)

fun HabitNumericEntrySchema.toEntity() = HabitNumericEntryEntity(
    habitId = habitId,
    epochDay = epochDay,
    value = value,
    updatedAt = updatedAt,
    deleted = deleted
)

// ── Category ───────────────────────────────────────────────────────

fun CategoryEntity.toSchema() = CategorySchema(
    id = id,
    name = name,
    position = position,
    syncId = syncId.takeIf { it.isNotBlank() },
    updatedAt = updatedAt,
    deleted = deleted
)

fun CategorySchema.toEntity() = CategoryEntity(
    id = id,
    name = name,
    position = position,
    syncId = syncId ?: "",
    updatedAt = updatedAt,
    deleted = deleted
)
