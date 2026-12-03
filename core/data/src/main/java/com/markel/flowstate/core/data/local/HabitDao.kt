package com.markel.flowstate.core.data.local

import androidx.room.*
import kotlinx.coroutines.flow.Flow

@Dao
interface HabitDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertHabit(habit: HabitEntity): Long

    @Delete
    suspend fun deleteHabit(habit: HabitEntity)

    @Update
    suspend fun updateHabit(habit: HabitEntity)

    @Transaction
    @Query("SELECT * FROM habits WHERE deleted = 0")
    fun getHabitsWithEntries(): Flow<List<HabitWithEntries>>

    @Query("SELECT * FROM habits WHERE id = :id AND deleted = 0")
    suspend fun getHabitById(id: Int): HabitEntity?

    @Query("SELECT * FROM habits WHERE id = :id AND deleted = 0")
    fun getHabitFlow(id: Int): Flow<HabitEntity?>

    @Query("SELECT * FROM habit_entries WHERE habitId = :habitId AND deleted = 0")
    fun getEntriesForHabit(habitId: Int): Flow<List<HabitEntryEntity>>

    @Query("SELECT * FROM habit_entries WHERE habitId = :habitId AND completedAt = :epochDay AND deleted = 0")
    suspend fun getEntry(habitId: Int, epochDay: Long): HabitEntryEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertEntry(entry: HabitEntryEntity)

    @Query("DELETE FROM habit_entries WHERE habitId = :habitId AND completedAt = :epochDay")
    suspend fun deleteEntry(habitId: Int, epochDay: Long)

    // toggle en una sola transacción
    @Transaction
    suspend fun toggleEntry(habitId: Int, epochDay: Long) {
        val existing = getEntry(habitId, epochDay)
        if (existing != null) {
            // Tombstone instead of a hard delete so the removal can sync.
            tombstoneEntry(habitId, epochDay, System.currentTimeMillis())
        } else {
            insertEntry(
                HabitEntryEntity(
                    habitId = habitId,
                    completedAt = epochDay,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    @Query("SELECT habitId, completedAt as epochDay FROM habit_entries WHERE deleted = 0")
    fun getAllEntries(): Flow<List<HabitEntryFlatEntity>>  // only the entries of boolean habits

    @Query("UPDATE habits SET position = :position, updatedAt = :updatedAt WHERE id = :id")
    suspend fun updatePosition(id: Int, position: Int, updatedAt: Long = System.currentTimeMillis())

    @Query("UPDATE habit_entries SET deleted = 1, updatedAt = :updatedAt WHERE habitId = :habitId AND completedAt = :epochDay")
    suspend fun tombstoneEntry(habitId: Int, epochDay: Long, updatedAt: Long)

    @Query("SELECT * FROM habit_numeric_entries WHERE habitId = :habitId AND deleted = 0 ORDER BY epochDay DESC")
    fun getNumericEntries(habitId: Int): Flow<List<HabitNumericEntryEntity>>

    @Query("SELECT * FROM habit_numeric_entries WHERE deleted = 0 ORDER BY epochDay DESC")
    fun getAllNumericEntries(): Flow<List<HabitNumericEntryEntity>>  // Numeric entries

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsertNumericEntry(entry: HabitNumericEntryEntity)

    @Query("DELETE FROM habit_numeric_entries WHERE habitId = :habitId AND epochDay = :epochDay")
    suspend fun deleteNumericEntry(habitId: Int, epochDay: Long)

    // ── One-shot queries (for backup) ────────────────────────────────

    @Transaction
    @Query("SELECT * FROM habits WHERE deleted = 0")
    suspend fun getAllHabitsOnce(): List<HabitWithEntries>

    @Query("SELECT * FROM habit_entries WHERE deleted = 0")
    suspend fun getAllEntriesOnce(): List<HabitEntryEntity>

    @Query("SELECT * FROM habit_numeric_entries WHERE deleted = 0")
    suspend fun getAllNumericEntriesOnce(): List<HabitNumericEntryEntity>

    // ── Sync queries (v22) ───────────────────────────────────────────

    @Query("SELECT * FROM habits WHERE syncId = :syncId LIMIT 1")
    suspend fun getHabitBySyncId(syncId: String): HabitEntity?

    @Query("SELECT * FROM habits WHERE updatedAt > :since")
    suspend fun getHabitsChangedSince(since: Long): List<HabitEntity>

    @Query("SELECT * FROM habit_entries WHERE updatedAt > :since")
    suspend fun getEntriesChangedSince(since: Long): List<HabitEntryEntity>

    @Query("SELECT * FROM habit_numeric_entries WHERE updatedAt > :since")
    suspend fun getNumericEntriesChangedSince(since: Long): List<HabitNumericEntryEntity>

    /** Numeric entry lookup including tombstones — needed for LWW compare. */
    @Query("SELECT * FROM habit_numeric_entries WHERE habitId = :habitId AND epochDay = :epochDay")
    suspend fun getNumericEntryAny(habitId: Int, epochDay: Long): HabitNumericEntryEntity?

    @Query("UPDATE habits SET deleted = 1, updatedAt = :updatedAt WHERE id = :id")
    suspend fun tombstoneHabit(id: Int, updatedAt: Long): Int

}