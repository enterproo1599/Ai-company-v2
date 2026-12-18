package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.ChangeRequestEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.FileRecordEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.RiskLevel
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProjectRepository
import com.example.ui.components.ScreenUiState
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

data class PlanReviewContentData(
    val projects: List<ProjectEntity>,
    val project: ProjectEntity,
    val plan: ProjectPlanDto?,
    val tasks: List<TaskEntity>,
    val dependencies: List<TaskDependencyEntity>,
    val approvals: List<ApprovalEntity>,
    val changeRequests: List<ChangeRequestEntity>,
    val activeEmployees: List<EmployeeEntity>,
    val autoApprovePlans: Boolean,
    val isPlanning: Boolean,
    val projectReviews: List<ReviewEntity> = emptyList(),
    val projectFiles: List<FileRecordEntity> = emptyList()
)

@OptIn(ExperimentalCoroutinesApi::class)
class PlanReviewViewModel(
    private val projectRepository: ProjectRepository,
    private val organizationRepository: OrganizationRepository
) : ViewModel() {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val selectedProjectId = MutableStateFlow<String?>(null)
    private val isPlanning = MutableStateFlow(false)
    private val loadError = MutableStateFlow<String?>(null)
    private val _execSummaryText = MutableStateFlow<String?>(null)
    val execSummaryText: StateFlow<String?> = _execSummaryText
    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()

    val uiState: StateFlow<ScreenUiState<PlanReviewContentData>> = combine(
        projectRepository.observeProjects(),
        selectedProjectId,
        organizationRepository.observeEmployees(),
        projectRepository.observeAutoApprovePlans(),
        isPlanning,
        loadError
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val projects = values[0] as List<ProjectEntity>
        val selectedId = values[1] as String?
        @Suppress("UNCHECKED_CAST")
        val employees = values[2] as List<EmployeeEntity>
        val autoApprove = values[3] as Boolean
        val planning = values[4] as Boolean
        val err = values[5] as String?

        val activeProject = projects.firstOrNull { it.id == selectedId } ?: projects.firstOrNull()
        PlanHeaderState(
            projects = projects,
            activeProject = activeProject,
            activeEmployees = employees.filter { it.status == EmployeeStatus.ACTIVE },
            autoApprove = autoApprove,
            planning = planning,
            err = err
        )
    }.flatMapLatest { header ->
        val proj = header.activeProject
        when {
            header.err != null -> flowOf(ScreenUiState.Error(header.err))
            proj == null -> flowOf(
                ScreenUiState.Empty(
                    "No active projects",
                    "Submit a project request in Command to view its plan and Kanban board."
                )
            )
            else -> combine(
                projectRepository.observeTasks(proj.id),
                projectRepository.observeDependencies(proj.id),
                projectRepository.observeApprovals(proj.id),
                projectRepository.observeChangeRequests(proj.id),
                projectRepository.observeProjectReviews(proj.id),
                projectRepository.observeProjectFiles(proj.id)
            ) { arr ->
                @Suppress("UNCHECKED_CAST")
                val tasks = arr[0] as List<TaskEntity>
                @Suppress("UNCHECKED_CAST")
                val deps = arr[1] as List<TaskDependencyEntity>
                @Suppress("UNCHECKED_CAST")
                val approvals = arr[2] as List<ApprovalEntity>
                @Suppress("UNCHECKED_CAST")
                val crs = arr[3] as List<ChangeRequestEntity>
                @Suppress("UNCHECKED_CAST")
                val projReviews = arr[4] as List<ReviewEntity>
                @Suppress("UNCHECKED_CAST")
                val projFiles = arr[5] as List<FileRecordEntity>
                val plan = proj.planJson?.let {
                    runCatching { json.decodeFromString<ProjectPlanDto>(it) }.getOrNull()
                }
                ScreenUiState.Content(
                    PlanReviewContentData(
                        projects = header.projects,
                        project = proj,
                        plan = plan,
                        tasks = tasks,
                        dependencies = deps,
                        approvals = approvals,
                        changeRequests = crs,
                        activeEmployees = header.activeEmployees,
                        autoApprovePlans = header.autoApprove,
                        isPlanning = header.planning,
                        projectReviews = projReviews,
                        projectFiles = projFiles
                    )
                )
            }
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ScreenUiState.Loading
    )

    private data class PlanHeaderState(
        val projects: List<ProjectEntity>,
        val activeProject: ProjectEntity?,
        val activeEmployees: List<EmployeeEntity>,
        val autoApprove: Boolean,
        val planning: Boolean,
        val err: String?
    )

    fun selectProject(projectId: String) {
        selectedProjectId.value = projectId
        loadError.value = null
    }

    fun clearError() {
        loadError.value = null
    }

    fun generatePlan(projectId: String) {
        viewModelScope.launch {
            isPlanning.value = true
            loadError.value = null
            projectRepository.generatePlan(projectId)
                .onSuccess {
                    _events.emit("PMO generated DAG task plan successfully!")
                }
                .onFailure { ex ->
                    loadError.value = ex.message ?: "Failed to generate plan"
                    _events.emit(ex.message ?: "Failed to generate plan")
                }
            isPlanning.value = false
        }
    }

    fun updateTask(
        projectId: String,
        taskId: String,
        title: String,
        description: String,
        ownerId: String,
        reviewerId: String,
        riskLevel: RiskLevel,
        acceptanceCriteria: String
    ) {
        viewModelScope.launch {
            projectRepository.updateTaskBeforeLock(
                projectId = projectId,
                taskId = taskId,
                title = title,
                description = description,
                ownerId = ownerId,
                reviewerId = reviewerId,
                riskLevel = riskLevel,
                acceptanceCriteria = acceptanceCriteria
            ).onSuccess {
                _events.emit("Task updated")
            }.onFailure { ex ->
                _events.emit(ex.message ?: "Failed to update task")
            }
        }
    }

    fun reorderTask(projectId: String, taskId: String, moveUp: Boolean) {
        viewModelScope.launch {
            projectRepository.reorderTaskBeforeLock(projectId, taskId, moveUp)
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to reorder task") }
        }
    }

    fun approveAndLockPlan(projectId: String, note: String? = null) {
        viewModelScope.launch {
            isPlanning.value = true
            projectRepository.approveAndLockPlan(projectId, note)
                .onSuccess {
                    _events.emit("Plan approved & locked! Execution started.")
                }
                .onFailure { ex ->
                    _events.emit(ex.message ?: "Failed to lock plan")
                }
            isPlanning.value = false
        }
    }

    fun rejectPlan(projectId: String, reason: String) {
        viewModelScope.launch {
            isPlanning.value = true
            projectRepository.rejectPlan(projectId, reason)
                .onSuccess {
                    _events.emit("Plan rejected and returned for PMO revision.")
                }
                .onFailure { ex ->
                    _events.emit(ex.message ?: "Failed to reject plan")
                }
            isPlanning.value = false
        }
    }

    fun setAutoApprove(enabled: Boolean) {
        viewModelScope.launch {
            projectRepository.setAutoApprovePlans(enabled)
        }
    }

    fun submitChangeRequest(projectId: String, description: String, impactSummary: String) {
        viewModelScope.launch {
            projectRepository.submitChangeRequest(projectId, description, impactSummary)
                .onSuccess {
                    _events.emit("Change Request submitted for approval.")
                }
                .onFailure { ex ->
                    _events.emit(ex.message ?: "Failed to submit Change Request")
                }
        }
    }

    fun decideChangeRequest(changeRequestId: String, approve: Boolean, note: String? = null) {
        viewModelScope.launch {
            projectRepository.decideChangeRequest(changeRequestId, approve, note)
                .onSuccess {
                    _events.emit(if (approve) "Change Request approved." else "Change Request rejected.")
                }
                .onFailure { ex ->
                    _events.emit(ex.message ?: "Failed to update Change Request")
                }
        }
    }

    fun startExecution(projectId: String) {
        viewModelScope.launch {
            projectRepository.startExecution(projectId)
                .onSuccess { _events.emit("DAG execution started.") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to start execution") }
        }
    }

    fun pauseExecution(projectId: String) {
        viewModelScope.launch {
            projectRepository.pauseExecution(projectId)
                .onSuccess { _events.emit("Execution paused.") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to pause execution") }
        }
    }

    fun resumeExecution(projectId: String) {
        viewModelScope.launch {
            projectRepository.resumeExecution(projectId)
                .onSuccess { _events.emit("Execution resumed.") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to resume execution") }
        }
    }

    fun stopExecution(projectId: String) {
        viewModelScope.launch {
            projectRepository.stopExecution(projectId)
                .onSuccess { _events.emit("Execution stopped.") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to stop execution") }
        }
    }

    fun unblockTask(projectId: String, taskId: String) {
        viewModelScope.launch {
            projectRepository.unblockTask(projectId, taskId)
                .onSuccess { _events.emit("Task unblocked and queued for retry.") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to unblock task") }
        }
    }

    fun observeReviews(taskId: String): Flow<List<ReviewEntity>> =
        projectRepository.observeReviews(taskId)

    fun loadExecSummary(projectId: String) {
        viewModelScope.launch {
            projectRepository.readWorkspaceText(projectId, "exec_summary.md")
                .onSuccess { text -> _execSummaryText.value = text }
                .onFailure { _execSummaryText.value = null }
        }
    }

    fun runFinalQa(projectId: String) {
        viewModelScope.launch {
            isPlanning.value = true
            projectRepository.runFinalQa(projectId)
                .onSuccess { passed ->
                    loadExecSummary(projectId)
                    _events.emit(
                        if (passed) "Final QA passed! Awaiting Chairman sign-off."
                        else "Final QA requested rework."
                    )
                }
                .onFailure { ex ->
                    _events.emit(ex.message ?: "Final QA failed")
                }
            isPlanning.value = false
        }
    }

    fun decideSignOff(projectId: String, approve: Boolean, note: String? = null) {
        viewModelScope.launch {
            projectRepository.decideSignOff(projectId, approve, note)
                .onSuccess {
                    _events.emit(if (approve) "Project signed off and delivered!" else "Returned to execution for revisions.")
                }
                .onFailure { ex ->
                    _events.emit(ex.message ?: "Failed to update sign-off")
                }
        }
    }

    fun archiveProject(projectId: String) {
        viewModelScope.launch {
            projectRepository.archiveProject(projectId)
                .onSuccess { _events.emit("Project archived.") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to archive project") }
        }
    }

    fun approveBudgetOverrun(projectId: String, approvalId: String) {
        viewModelScope.launch {
            projectRepository.approveBudgetOverrunAndResume(projectId, approvalId)
                .onSuccess { _events.emit("Budget cap increased and execution resumed.") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to approve budget") }
        }
    }
}
