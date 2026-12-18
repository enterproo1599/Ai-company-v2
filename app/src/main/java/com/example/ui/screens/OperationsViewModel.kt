// Ported/adapted from NousResearch/hermes-agent agent/activity_tracking.py & approval/
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.bridge.TermuxBridgeClient
import com.example.data.room.AppDatabase
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.OperationEventEntity
import com.example.data.room.entity.SkillEntity
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.HermesMemorySnapshot
import com.example.domain.engine.OperationEventRecorder
import com.example.domain.engine.SkillManager
import com.example.domain.models.ApprovalKind
import com.example.domain.models.ApprovalStatus
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class OperationsUiState(
    val allEvents: List<OperationEventEntity> = emptyList(),
    val filteredEvents: List<OperationEventEntity> = emptyList(),
    val pendingApprovals: List<ApprovalEntity> = emptyList(),
    val activeSkills: List<SkillEntity> = emptyList(),
    val memorySnapshot: HermesMemorySnapshot = HermesMemorySnapshot(emptyList(), emptyList()),
    val selectedCategory: String = "ALL",
    val searchQuery: String = "",
    val runningCount: Int = 0
)

class OperationsViewModel(
    private val database: AppDatabase,
    private val operationRecorder: OperationEventRecorder,
    private val hermesMemoryEngine: HermesMemoryEngine? = null,
    private val skillManager: SkillManager? = null,
    private val termuxBridgeClient: TermuxBridgeClient? = null
) : ViewModel() {

    private val selectedCategoryFlow = MutableStateFlow("ALL")
    private val searchQueryFlow = MutableStateFlow("")
    private val memorySnapshotFlow = MutableStateFlow(HermesMemorySnapshot(emptyList(), emptyList()))
    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()

    init {
        refreshMemorySnapshot()
    }

    val uiState: StateFlow<OperationsUiState> = combine(
        operationRecorder.observeOperations(300),
        database.projectDao().observeAllPendingApprovals(),
        skillManager?.observeSkills() ?: database.hermesDao().observeSkills(),
        selectedCategoryFlow,
        searchQueryFlow,
        memorySnapshotFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val ops = values[0] as List<OperationEventEntity>
        @Suppress("UNCHECKED_CAST")
        val approvals = values[1] as List<ApprovalEntity>
        @Suppress("UNCHECKED_CAST")
        val skills = values[2] as List<SkillEntity>
        val category = values[3] as String
        val query = values[4] as String
        val snapshot = values[5] as HermesMemorySnapshot

        val filtered = ops.filter { ev ->
            val catOk = category == "ALL" || ev.category.equals(category, ignoreCase = true)
            val qOk = query.isBlank() ||
                ev.title.contains(query, ignoreCase = true) ||
                ev.detail.contains(query, ignoreCase = true) ||
                (ev.employeeId?.contains(query, ignoreCase = true) == true)
            catOk && qOk
        }

        OperationsUiState(
            allEvents = ops,
            filteredEvents = filtered,
            pendingApprovals = approvals,
            activeSkills = skills.filter { it.enabled },
            memorySnapshot = snapshot,
            selectedCategory = category,
            searchQuery = query,
            runningCount = ops.count { it.status == "RUNNING" }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = OperationsUiState()
    )

    fun selectCategory(category: String) {
        selectedCategoryFlow.value = category
    }

    fun setSearchQuery(query: String) {
        searchQueryFlow.value = query
    }

    fun refreshMemorySnapshot() {
        viewModelScope.launch {
            hermesMemoryEngine?.let {
                memorySnapshotFlow.value = it.getSnapshot()
            }
        }
    }

    fun addCuratedMemory(target: String, content: String) {
        viewModelScope.launch {
            val engine = hermesMemoryEngine ?: return@launch
            val res = engine.applyMutation(target = target, action = "add", content = content, actorEmployeeId = "chairman")
            refreshMemorySnapshot()
            _events.emit(res.getOrElse { it.message ?: "Memory update failed" })
        }
    }

    fun removeCuratedMemory(target: String, content: String) {
        viewModelScope.launch {
            val engine = hermesMemoryEngine ?: return@launch
            val res = engine.applyMutation(target = target, action = "remove", content = content, oldText = content, actorEmployeeId = "chairman")
            refreshMemorySnapshot()
            _events.emit(res.getOrElse { it.message ?: "Memory remove failed" })
        }
    }

    fun clearOperationsLog() {
        viewModelScope.launch {
            operationRecorder.clearAll()
            _events.emit("Operations log cleared.")
        }
    }

    fun decideApproval(approval: ApprovalEntity, approved: Boolean) {
        viewModelScope.launch {
            val now = System.currentTimeMillis()
            val updated = approval.copy(
                status = if (approved) ApprovalStatus.APPROVED else ApprovalStatus.REJECTED,
                decidedAt = now
            )
            database.projectDao().upsertApproval(updated)
            operationRecorder.recordInstant(
                category = "APPROVAL",
                projectId = approval.projectId,
                taskId = approval.refId,
                employeeId = "chairman",
                title = "${if (approved) "Approved" else "Rejected"}: ${approval.kind.name}",
                detail = approval.note.orEmpty(),
                status = if (approved) "SUCCESS" else "WARNING"
            )

            if (approved && approval.kind == ApprovalKind.TERMUX_COMMAND && termuxBridgeClient != null) {
                val rawNote = approval.note.orEmpty()
                val cmdPart = rawNote.substringBefore(" — requested by ").trim()
                val cwdMatch = Regex("\\[cwd=(.+?)\\]").find(cmdPart)
                val workdir = cwdMatch?.groupValues?.getOrNull(1)
                val cleanCmd = cmdPart.replace(Regex("\\s*\\[cwd=.+?\\]"), "").trim()
                if (cleanCmd.isNotBlank()) {
                    val execRes = termuxBridgeClient.executeCommand(
                        projectId = approval.projectId,
                        taskId = approval.refId,
                        employeeId = "chairman",
                        employeeName = "Chairman",
                        command = cleanCmd,
                        workdir = workdir,
                        bypassApprovalGate = true
                    )
                    _events.emit(
                        execRes.getOrElse { "Termux execution error: ${it.message}" }
                    )
                    return@launch
                }
            }

            _events.emit(
                if (approved) "Approval granted (${approval.kind.name})."
                else "Approval rejected (${approval.kind.name})."
            )
        }
    }
}
