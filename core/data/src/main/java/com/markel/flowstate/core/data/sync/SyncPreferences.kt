package com.markel.flowstate.core.data.sync

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.longPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import javax.inject.Inject
import javax.inject.Singleton

private val Context.syncDataStore: DataStore<Preferences> by preferencesDataStore(name = "sync_preferences")

/**
 * Persisted sync configuration and state.
 *
 * Holds the sync-service URL, the sync token (this service's OWN token —
 * never the Hermes API key), the pull cursor (a *server* timestamp) and
 * the push watermark (a *device* timestamp; the two clocks are kept
 * separate on purpose, see [SyncRepository]).
 */
@Singleton
class SyncPreferences @Inject constructor(
    @ApplicationContext private val context: Context
) {
    private val SERVER_URL = stringPreferencesKey("sync_server_url")
    private val TOKEN = stringPreferencesKey("sync_token")
    private val LAST_CURSOR = longPreferencesKey("sync_last_cursor")
    private val LAST_PUSH_WATERMARK = longPreferencesKey("sync_last_push_watermark")
    private val LAST_SYNC_TIME = longPreferencesKey("sync_last_time")
    private val LAST_SYNC_STATUS = stringPreferencesKey("sync_last_status")

    val serverUrl: Flow<String> = context.syncDataStore.data.map { it[SERVER_URL] ?: "" }
    val token: Flow<String> = context.syncDataStore.data.map { it[TOKEN] ?: "" }

    /** Server timestamp cursor for the next pull (`since`). 0 = full pull. */
    val lastCursor: Flow<Long> = context.syncDataStore.data.map { it[LAST_CURSOR] ?: 0L }

    /** Device timestamp: local changes with updatedAt <= this were pushed. */
    val lastPushWatermark: Flow<Long> =
        context.syncDataStore.data.map { it[LAST_PUSH_WATERMARK] ?: 0L }

    /** Wall-clock time of the last successful sync, for the Settings UI. */
    val lastSyncTime: Flow<Long> = context.syncDataStore.data.map { it[LAST_SYNC_TIME] ?: 0L }
    val lastSyncStatus: Flow<String> = context.syncDataStore.data.map { it[LAST_SYNC_STATUS] ?: "" }

    suspend fun currentServerUrl(): String = serverUrl.first()
    suspend fun currentToken(): String = token.first()
    suspend fun currentCursor(): Long = lastCursor.first()
    suspend fun currentPushWatermark(): Long = lastPushWatermark.first()

    suspend fun saveServerUrl(url: String) {
        context.syncDataStore.edit { it[SERVER_URL] = url.trim() }
    }

    suspend fun saveToken(token: String) {
        context.syncDataStore.edit { it[TOKEN] = token.trim() }
    }

    suspend fun saveProgress(cursor: Long, pushWatermark: Long) {
        context.syncDataStore.edit {
            it[LAST_CURSOR] = cursor
            it[LAST_PUSH_WATERMARK] = pushWatermark
            it[LAST_SYNC_TIME] = System.currentTimeMillis()
            it[LAST_SYNC_STATUS] = "OK"
        }
    }

    suspend fun saveStatus(status: String) {
        context.syncDataStore.edit { it[LAST_SYNC_STATUS] = status }
    }
}
