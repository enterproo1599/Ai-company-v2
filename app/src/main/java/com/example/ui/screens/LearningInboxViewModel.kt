package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.AppDatabase
import com.example.data.room.entity.LearningEventEntity
import com.example.domain.engine.ContextManager
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.learning.LearningEventPayload
import com.example.domain.learning.ReflectionService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

data class LearningInboxItem(
    val entity: LearningEventEntity,
    val payload: LearningEventPayload
)

data class LearningInboxUiState(
    val items: List<LearningInboxItem> = emptyList(),
    val learningMode: String = ReflectionService.MODE_AUTO_LOW_RISK,
    val lowCostMode: Boolean = false,
    val forgetQuery: String = "",
    val statusMessage: String? = null,
    val filterStatus: String = "ALL" // ALL, PENDING, APPLIED, REJECTED, ROLLED_BACK
)

class LearningInboxViewModel(
    private val database: AppDatabase,
    private val reflectionService: ReflectionService,
    private val hermesMemoryEngine: HermesMemoryEngine
) : ViewModel() {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val _uiState = MutableStateFlow(LearningInboxUiState())
    val uiState: StateFlow<LearningInboxUiState> = _uiState.asStateFlow()

    init {
        viewModelScope.launch {
            val mode = reflectionService.getLearningMode()
            val lowCost = database.storageDao().getSetting(ContextManager.KEY_LOW_COST_MODE) == "true"
            _uiState.update { it.copy(learningMode = mode, lowCostMode = lowCost) }
        }
        viewModelScope.launch {
            database.v6Dao().observeLearningEvents().collect { entities ->
                val mapped = entities.mapNotNull { e ->
                    val payload = runCatching {
                        json.decodeFromString<LearningEventPayload>(e.payloadJson)
                    }.getOrNull() ?: return@mapNotNull null
                    LearningInboxItem(e, payload)
                }
                _uiState.update { it.copy(items = mapped) }
            }
        }
    }

    fun setFilter(filter: String) {
        _uiState.update { it.copy(filterStatus = filter) }
    }

    fun setForgetQuery(query: String) {
        _uiState.update { it.copy(forgetQuery = query) }
    }

    fun toggleLearningMode(autoLowRisk: Boolean) {
        val next = if (autoLowRisk) ReflectionService.MODE_AUTO_LOW_RISK else ReflectionService.MODE_REVIEW
        viewModelScope.launch {
            reflectionService.setLearningMode(next)
            _uiState.update { it.copy(learningMode = next, statusMessage = "Learning mode: $next") }
        }
    }

    fun toggleLowCostMode(enabled: Boolean) {
        viewModelScope.launch {
            database.storageDao().putSetting(com.example.data.room.entity.SettingEntity(ContextManager.KEY_LOW_COST_MODE, enabled.toString()))
            _uiState.update { it.copy(lowCostMode = enabled, statusMessage = "Low-cost mode: ${if (enabled) "ON" else "OFF"}") }
        }
    }

    fun accept(eventId: String, editedNewText: String? = null) {
        viewModelScope.launch {
            val ok = reflectionService.acceptEvent(eventId, editedNewText)
            _uiState.update { it.copy(statusMessage = if (ok) "Applied learning item." else "Rejected unsafe or invalid edit.") }
        }
    }

    fun reject(eventId: String) {
        viewModelScope.launch {
            val ok = reflectionService.rejectEvent(eventId)
            _uiState.update { it.copy(statusMessage = if (ok) "Dismissed learning item." else "Unable to dismiss item.") }
        }
    }

    fun rollback(eventId: String) {
        viewModelScope.launch {
            val ok = reflectionService.rollbackEvent(eventId)
            _uiState.update { it.copy(statusMessage = if (ok) "Rolled back change." else "Rollback unavailable for this item.") }
        }
    }

    fun forgetAboutQuery() {
        val q = _uiState.value.forgetQuery.trim()
        if (q.isBlank()) return
        viewModelScope.launch {
            val removed = hermesMemoryEngine.forgetAbout(q)
            _uiState.update {
                it.copy(
                    forgetQuery = "",
                    statusMessage = "Removed $removed memory entr${if (removed == 1) "y" else "ies"} matching \"$q\"."
                )
            }
        }
    }

    fun clearStatusMessage() {
        _uiState.update { it.copy(statusMessage = null) }
    }
}
