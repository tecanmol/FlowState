package com.markel.flowstate.feature.settings

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.markel.flowstate.core.data.sync.SyncPreferences
import com.markel.flowstate.core.data.sync.SyncRepository
import com.markel.flowstate.core.data.sync.SyncResult
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import javax.inject.Inject

/** UI state for the Live Sync section on the Backup / Integrations screen. */
data class SyncUiState(
    val serverUrl: String = "",
    val token: String = "",
    val lastSyncTime: Long = 0L,
    val status: String = "",
    val isSyncing: Boolean = false,
    /** One-shot result message, cleared by the UI once shown. */
    val resultMessage: SyncResultMessage? = null
)

sealed interface SyncResultMessage {
    data class Success(val pushed: Int, val pulled: Int) : SyncResultMessage
    data object NotConfigured : SyncResultMessage
    data class Failure(val message: String) : SyncResultMessage
}

@HiltViewModel
class SyncViewModel @Inject constructor(
    private val syncRepository: SyncRepository,
    private val syncPreferences: SyncPreferences
) : ViewModel() {

    private val _state = MutableStateFlow(SyncUiState())
    val state: StateFlow<SyncUiState> = _state.asStateFlow()

    init {
        viewModelScope.launch {
            _state.value = _state.value.copy(
                serverUrl = syncPreferences.serverUrl.first(),
                token = syncPreferences.token.first()
            )
        }
        viewModelScope.launch {
            syncPreferences.lastSyncTime.collect { time ->
                _state.value = _state.value.copy(lastSyncTime = time)
            }
        }
        viewModelScope.launch {
            syncPreferences.lastSyncStatus.collect { status ->
                _state.value = _state.value.copy(status = status)
            }
        }
    }

    fun onServerUrlChange(url: String) {
        _state.value = _state.value.copy(serverUrl = url)
    }

    fun onTokenChange(token: String) {
        _state.value = _state.value.copy(token = token)
    }

    fun saveConfig() {
        viewModelScope.launch {
            syncPreferences.saveServerUrl(_state.value.serverUrl)
            syncPreferences.saveToken(_state.value.token)
        }
    }

    /** Saves the current fields first, then runs a full push + pull cycle. */
    fun syncNow() {
        viewModelScope.launch {
            syncPreferences.saveServerUrl(_state.value.serverUrl)
            syncPreferences.saveToken(_state.value.token)
            _state.value = _state.value.copy(isSyncing = true, resultMessage = null)
            val message = when (val result = syncRepository.syncNow()) {
                is SyncResult.Success -> SyncResultMessage.Success(result.pushed, result.pulled)
                SyncResult.NotConfigured -> SyncResultMessage.NotConfigured
                is SyncResult.Failure -> SyncResultMessage.Failure(result.message)
            }
            _state.value = _state.value.copy(isSyncing = false, resultMessage = message)
        }
    }

    fun clearResultMessage() {
        _state.value = _state.value.copy(resultMessage = null)
    }
}
