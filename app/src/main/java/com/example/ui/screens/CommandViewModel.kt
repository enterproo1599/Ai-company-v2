package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.ProjectEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.CeoIntakeResult
import com.example.domain.models.ClarifyingQuestionItem
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectStatus
import com.example.domain.repository.PendingAttachment
import com.example.domain.repository.ProjectRepository
import com.example.domain.usecases.RoutingSlashCommandHandler
import com.example.domain.usecases.SlashCommandContext
import com.example.domain.usecases.SlashCommandOutcome
import com.example.ui.components.ScreenUiState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.json.Json

data class CommandContentData(
    val projects: List<ProjectEntity>,
    val activeProject: ProjectEntity? = null,
    val activeBrief: ProjectBrief? = null,
    val pendingQuestions: List<ClarifyingQuestionItem> = emptyList(),
    val pendingApprovals: List<ApprovalEntity> = emptyList(),
    val isProcessing: Boolean = false,
    val currentClarificationAnswers: Map<Int, String> = emptyMap()
)

class CommandViewModel(
    private val projectRepository: ProjectRepository,
    private val demoProjectRunner: com.example.domain.usecases.DemoProjectRunner? = null,
    private val routingSlashCommandHandler: RoutingSlashCommandHandler? = null
) : ViewModel() {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val isProcessing = MutableStateFlow(false)
    private val activeProjectId = MutableStateFlow<String?>(null)
    private val pendingQuestions = MutableStateFlow<List<ClarifyingQuestionItem>>(emptyList())
    private val clarificationAnswers = MutableStateFlow<Map<Int, String>>(emptyMap())
    private val loadError = MutableStateFlow<String?>(null)
    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()

    val uiState: StateFlow<ScreenUiState<CommandContentData>> = combine(
        projectRepository.observeProjects(),
        projectRepository.observeAllPendingApprovals(),
        activeProjectId,
        pendingQuestions,
        isProcessing,
        clarificationAnswers,
        loadError
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val projects = values[0] as List<ProjectEntity>
        @Suppress("UNCHECKED_CAST")
        val approvals = values[1] as List<ApprovalEntity>
        val activeId = values[2] as String?
        @Suppress("UNCHECKED_CAST")
        val questions = values[3] as List<ClarifyingQuestionItem>
        val processing = values[4] as Boolean
        @Suppress("UNCHECKED_CAST")
        val answers = values[5] as Map<Int, String>
        val err = values[6] as String?

        val activeProj = projects.firstOrNull { it.id == activeId } ?: projects.firstOrNull()
        val parsedBrief = activeProj?.briefJson?.let { raw ->
            runCatching { json.decodeFromString<ProjectBrief>(raw) }.getOrNull()
        }

        when {
            err != null -> ScreenUiState.Error(err)
            else -> ScreenUiState.Content(
                CommandContentData(
                    projects = projects,
                    activeProject = activeProj,
                    activeBrief = parsedBrief,
                    pendingQuestions = if (activeProj?.status == ProjectStatus.CLARIFYING) questions else emptyList(),
                    pendingApprovals = approvals,
                    isProcessing = processing,
                    currentClarificationAnswers = answers
                )
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ScreenUiState.Loading
    )

    fun submitRequest(
        rawRequest: String,
        language: AppLanguage,
        attachments: List<PendingAttachment> = emptyList(),
        priority: String = "NORMAL",
        deadline: String = ""
    ) {
        val clean = rawRequest.trim()
        if (clean.isEmpty()) return
        if (routingSlashCommandHandler?.isRoutingSlashCommand(clean) == true) {
            viewModelScope.launch {
                isProcessing.value = true
                loadError.value = null
                when (
                    val outcome = routingSlashCommandHandler.handleIfCommand(
                        rawInput = clean,
                        context = SlashCommandContext.COMMAND_DESK,
                        activeProjectId = activeProjectId.value
                    )
                ) {
                    is SlashCommandOutcome.Handled -> _events.emit(outcome.message)
                    is SlashCommandOutcome.Error -> _events.emit(outcome.message)
                    SlashCommandOutcome.NotACommand -> Unit
                }
                isProcessing.value = false
            }
            return
        }
        val metadataLine = buildList {
            if (priority.isNotBlank() && priority != "NORMAL") add("Priority: $priority")
            if (deadline.isNotBlank()) add("Deadline: ${deadline.trim()}")
        }.joinToString(" | ")
        val enrichedRequest = if (metadataLine.isNotEmpty()) "$clean\n[$metadataLine]" else clean
        viewModelScope.launch {
            isProcessing.value = true
            loadError.value = null
            projectRepository.submitProjectAndRunAutonomously(enrichedRequest, language.code, attachments)
                .onSuccess { projId ->
                    activeProjectId.value = projId
                    pendingQuestions.value = projectRepository.getPendingClarifications(projId)
                    clarificationAnswers.value = emptyMap()
                    val proj = projectRepository.getProject(projId)
                    val msg = when (proj?.status) {
                        ProjectStatus.CLARIFYING -> "External blocker requires Chairman attention."
                        ProjectStatus.AWAITING_APPROVAL -> "Plan ready for Chairman approval."
                        ProjectStatus.DELIVERED -> "Project completed & delivered!"
                        ProjectStatus.FAILED_WITH_REPORT -> "Stopped with failure report — check Timeline & Approvals."
                        else -> "Autonomous execution started!"
                    }
                    _events.emit(msg)
                }
                .onFailure { ex ->
                    loadError.value = ex.message ?: "Failed to submit request"
                    _events.emit(ex.message ?: "Failed to submit request")
                }
            isProcessing.value = false
        }
    }

    fun answerClarification(qNum: Int, answer: String) {
        val current = clarificationAnswers.value.toMutableMap()
        current[qNum] = answer
        clarificationAnswers.value = current
    }

    fun submitClarifications(projectId: String) {
        val answers = clarificationAnswers.value
        if (answers.isEmpty()) return
        viewModelScope.launch {
            isProcessing.value = true
            projectRepository.submitClarificationAnswers(projectId, answers)
                .onSuccess { intake ->
                    pendingQuestions.value = if (intake.isReady) emptyList() else intake.questions
                    clarificationAnswers.value = emptyMap()
                    if (intake.isReady) {
                        projectRepository.continueAutonomousPipeline(projectId)
                    }
                    _events.emit(if (intake.isReady) "Brief ready — autonomous pipeline resumed!" else "Clarifications submitted.")
                }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to submit clarifications") }
            isProcessing.value = false
        }
    }

    fun runCooRouting(projectId: String) {
        viewModelScope.launch {
            isProcessing.value = true
            projectRepository.executeCooRouting(projectId)
                .onSuccess { routing ->
                    _events.emit("COO routed project across ${routing.primaryDepartments.size} departments!")
                }
                .onFailure { ex -> _events.emit(ex.message ?: "Routing failed") }
            isProcessing.value = false
        }
    }

    fun selectProject(projectId: String) {
        activeProjectId.value = projectId
        viewModelScope.launch {
            pendingQuestions.value = projectRepository.getPendingClarifications(projectId)
            clarificationAnswers.value = emptyMap()
        }
    }

    fun runDemoProject(language: AppLanguage, onStarted: (String) -> Unit = {}) {
        val runner = demoProjectRunner ?: return
        viewModelScope.launch {
            isProcessing.value = true
            loadError.value = null
            runner.launchDemoProject(language)
                .onSuccess { projId ->
                    activeProjectId.value = projId
                    pendingQuestions.value = emptyList()
                    clarificationAnswers.value = emptyMap()
                    _events.emit("Demo project launched! Tracking execution in Projects.")
                    onStarted(projId)
                }
                .onFailure { ex ->
                    _events.emit(ex.message ?: "Failed to launch demo project")
                }
            isProcessing.value = false
        }
    }

    fun clearError() {
        loadError.value = null
    }
}
