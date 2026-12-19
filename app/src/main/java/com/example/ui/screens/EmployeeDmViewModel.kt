package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.dao.CollaborationDao
import com.example.data.room.entity.AgentTodoEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.MessageEntity
import com.example.domain.engine.AgentEvent
import com.example.domain.engine.AgentRuntime
import com.example.domain.engine.HookEngine
import com.example.domain.engine.PlanArtifact
import com.example.domain.engine.RunMode
import com.example.domain.engine.RunSpec
import com.example.domain.engine.RunSteeringController
import com.example.ui.components.agent.ApprovalDecision
import com.example.domain.models.AppLanguage
import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.MessageScope
import com.example.domain.models.Part
import com.example.domain.models.ProviderType
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProviderRepository
import com.example.domain.usecases.EmployeeModelResolver
import com.example.domain.usecases.FallbackLlmExecutor
import com.example.domain.usecases.RoutingSlashCommandHandler
import com.example.domain.usecases.SlashCommandContext
import com.example.domain.usecases.SlashCommandOutcome
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

data class AgentStepCard(
    val id: String,
    val step: Int,
    val kind: String, // THOUGHT, TOOL
    val title: String,
    val argumentsJson: String = "",
    val outputPreview: String = "",
    val offloadedPath: String? = null,
    val durationMs: Long = 0L,
    val success: Boolean = true,
    val isRunning: Boolean = false
)

data class PendingApprovalUi(
    val checkpointId: String,
    val callSignature: String,
    val tool: String,
    val reason: String,
    val preview: String
)

data class PendingClarificationUi(
    val checkpointId: String,
    val question: String,
    val options: List<String>,
    val defaultOption: String,
    val patienceSeconds: Int = 60
)

data class EmployeeDmUiState(
    val employee: EmployeeEntity? = null,
    val activeProviderLabel: String = "",
    val activeModelId: String = "",
    val activeEngine: String = "NATIVE",
    val cockpitMode: String = "SOLO",
    val activeRunId: String? = null,
    val fallbackActivated: Boolean = false,
    val messages: List<MessageEntity> = emptyList(),
    val streamingBuffer: String = "",
    val isStreaming: Boolean = false,
    val lastInTokens: Int = 0,
    val lastOutTokens: Int = 0,
    val totalCacheReadTokens: Int = 0,
    val cacheHitPercent: Int = 0,
    val lastCostUsd: Double = 0.0,
    val lastUsageEstimated: Boolean = false,
    val estimatedContextTokens: Int = 0,
    val contextWindowTokens: Int = 128_000,
    val steps: List<AgentStepCard> = emptyList(),
    val todos: List<AgentTodoEntity> = emptyList(),
    val pausedCheckpointId: String? = null,
    val pausedReason: String? = null,
    val pendingApproval: PendingApprovalUi? = null,
    val planProposal: PlanArtifact? = null,
    val pendingClarification: PendingClarificationUi? = null,
    val runtimeOfflineReason: String? = null,
    val errorMessage: String? = null
)

private data class DmRuntimeState(
    val streamingBuffer: String = "",
    val isStreaming: Boolean = false,
    val activeProviderLabel: String = "",
    val activeModelId: String = "",
    val activeEngine: String = "NATIVE",
    val cockpitMode: String = "SOLO",
    val activeRunId: String? = null,
    val fallbackActivated: Boolean = false,
    val lastInTokens: Int = 0,
    val lastOutTokens: Int = 0,
    val totalCacheReadTokens: Int = 0,
    val cacheHitPercent: Int = 0,
    val lastCostUsd: Double = 0.0,
    val lastUsageEstimated: Boolean = false,
    val estimatedContextTokens: Int = 0,
    val contextWindowTokens: Int = 128_000,
    val steps: List<AgentStepCard> = emptyList(),
    val todos: List<AgentTodoEntity> = emptyList(),
    val pausedCheckpointId: String? = null,
    val pausedReason: String? = null,
    val pendingApproval: PendingApprovalUi? = null,
    val planProposal: PlanArtifact? = null,
    val pendingClarification: PendingClarificationUi? = null,
    val runtimeOfflineReason: String? = null,
    val errorMessage: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class EmployeeDmViewModel(
    private val organizationRepository: OrganizationRepository,
    private val providerRepository: ProviderRepository,
    private val collaborationDao: CollaborationDao,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor,
    private val routingSlashCommandHandler: RoutingSlashCommandHandler? = null,
    private val agentRuntime: AgentRuntime? = null,
    private val steeringController: RunSteeringController? = null,
    private val hookEngine: HookEngine? = null
) : ViewModel() {

    private val activeEmployeeId = MutableStateFlow<String?>(null)
    private val runtime = MutableStateFlow(DmRuntimeState())
    private var activeJob: Job? = null

    val uiState: StateFlow<EmployeeDmUiState> = activeEmployeeId
        .flatMapLatest { empId ->
            if (empId.isNullOrBlank()) {
                flowOf(EmployeeDmUiState())
            } else {
                combine(
                    organizationRepository.observeEmployee(empId),
                    providerRepository.observeProviders(),
                    providerRepository.observeDefaultModel(),
                    collaborationDao.observeMessages(MessageScope.DM, empId),
                    runtime
                ) { emp, providers, defaultModel, messages, rt ->
                    val enabledIds = providers
                        .filter { it.provider.enabled && it.provider.type != ProviderType.VIDEO_ENDPOINT }
                        .map { it.provider.id }
                        .toSet()
                    val resolved = modelResolver.resolve(emp, defaultModel, enabledIds)
                    val primaryProvName = resolved.primary?.providerId?.let { pid ->
                        providers.firstOrNull { it.provider.id == pid }?.provider?.name
                    } ?: ""
                    EmployeeDmUiState(
                        employee = emp,
                        activeProviderLabel = rt.activeProviderLabel.ifBlank { primaryProvName },
                        activeModelId = rt.activeModelId.ifBlank { resolved.primary?.modelId.orEmpty() },
                        activeEngine = rt.activeEngine,
                        cockpitMode = rt.cockpitMode,
                        activeRunId = rt.activeRunId,
                        fallbackActivated = rt.fallbackActivated,
                        messages = messages,
                        streamingBuffer = rt.streamingBuffer,
                        isStreaming = rt.isStreaming,
                        lastInTokens = rt.lastInTokens,
                        lastOutTokens = rt.lastOutTokens,
                        totalCacheReadTokens = rt.totalCacheReadTokens,
                        cacheHitPercent = rt.cacheHitPercent,
                        lastCostUsd = rt.lastCostUsd,
                        lastUsageEstimated = rt.lastUsageEstimated,
                        estimatedContextTokens = rt.estimatedContextTokens,
                        contextWindowTokens = rt.contextWindowTokens,
                        steps = rt.steps,
                        todos = rt.todos,
                        pausedCheckpointId = rt.pausedCheckpointId,
                        pausedReason = rt.pausedReason,
                        pendingApproval = rt.pendingApproval,
                        planProposal = rt.planProposal,
                        pendingClarification = rt.pendingClarification,
                        runtimeOfflineReason = rt.runtimeOfflineReason,
                        errorMessage = rt.errorMessage
                    )
                }
            }
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = EmployeeDmUiState()
        )

    fun openEmployee(employeeId: String) {
        if (activeEmployeeId.value != employeeId) {
            stopStreaming()
            runtime.value = DmRuntimeState()
            activeEmployeeId.value = employeeId
        }
    }

    fun sendMessage(promptText: String, uiLanguage: AppLanguage) {
        val cleanPrompt = promptText.trim()
        val empId = activeEmployeeId.value ?: return
        if (cleanPrompt.isEmpty()) return

        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val emp = uiState.value.employee ?: organizationRepository.getEmployee(empId) ?: return@launch
            val priorMessages = uiState.value.messages.ifEmpty {
                collaborationDao.observeMessages(MessageScope.DM, emp.id).firstOrNull() ?: emptyList()
            }

            collaborationDao.insertMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    scope = MessageScope.DM,
                    scopeId = emp.id,
                    authorId = "chairman",
                    content = cleanPrompt,
                    createdAt = System.currentTimeMillis()
                )
            )

            if (routingSlashCommandHandler?.isRoutingSlashCommand(cleanPrompt) == true) {
                when (
                    val outcome = routingSlashCommandHandler.handleIfCommand(
                        rawInput = cleanPrompt,
                        context = SlashCommandContext.EMPLOYEE_DM,
                        activeEmployeeId = emp.id
                    )
                ) {
                    is SlashCommandOutcome.Handled -> {
                        collaborationDao.insertMessage(
                            MessageEntity(
                                id = UUID.randomUUID().toString(),
                                scope = MessageScope.DM,
                                scopeId = emp.id,
                                authorId = emp.id,
                                content = outcome.message,
                                createdAt = System.currentTimeMillis()
                            )
                        )
                        outcome.matchedRoute?.let { matched ->
                            runtime.value = runtime.value.copy(activeModelId = matched.modelId, errorMessage = null)
                        }
                    }
                    is SlashCommandOutcome.Error -> {
                        runtime.value = runtime.value.copy(errorMessage = outcome.message)
                    }
                    SlashCommandOutcome.NotACommand -> Unit
                }
                return@launch
            }

            val rt = agentRuntime
            if (rt == null) {
                runtime.value = runtime.value.copy(
                    isStreaming = false,
                    errorMessage = "AgentRuntime is unavailable."
                )
                return@launch
            }

            val historyMessages = priorMessages.takeLast(12).map { msg ->
                ChatMessage(
                    role = if (msg.authorId == "chairman") MessageRole.USER else MessageRole.ASSISTANT,
                    parts = listOf(Part.Text(msg.content))
                )
            }
            launchAgentRun(
                rt = rt,
                spec = RunSpec(
                    employee = emp,
                    goal = cleanPrompt,
                    mode = RunMode.DM,
                    replyLanguageHint = if (uiLanguage == AppLanguage.AR) "ar" else "en",
                    initialHistory = historyMessages,
                    engineOverride = runtime.value.activeEngine,
                    planMode = runtime.value.cockpitMode == "PLAN" || cleanPrompt.startsWith("/plan ")
                )
            )
        }
    }

    fun selectMode(mode: String) {
        runtime.value = runtime.value.copy(cockpitMode = mode.uppercase())
    }

    fun toggleEngine() {
        val next = if (runtime.value.activeEngine == "NATIVE") "HERMES" else "NATIVE"
        runtime.value = runtime.value.copy(activeEngine = next)
    }

    fun steerRun(text: String) {
        val runId = runtime.value.activeRunId ?: return
        steeringController?.enqueueSteer(runId, text)
    }

    fun safeStopRun() {
        val runId = runtime.value.activeRunId
        if (runId != null && steeringController != null) {
            viewModelScope.launch { steeringController.requestStop(runId) }
        } else {
            stopStreaming()
        }
    }

    fun approvePlan(plan: PlanArtifact, uiLanguage: AppLanguage) {
        val empId = activeEmployeeId.value ?: return
        val rt = agentRuntime ?: return
        val cpId = runtime.value.pausedCheckpointId ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val emp = uiState.value.employee ?: organizationRepository.getEmployee(empId) ?: return@launch
            runtime.value = runtime.value.copy(cockpitMode = "SOLO", planProposal = null)
            launchAgentRun(
                rt = rt,
                spec = RunSpec(
                    runId = runtime.value.activeRunId ?: UUID.randomUUID().toString(),
                    employee = emp,
                    goal = "",
                    mode = RunMode.DM,
                    replyLanguageHint = if (uiLanguage == AppLanguage.AR) "ar" else "en",
                    resumeCheckpointId = cpId,
                    planMode = true,
                    planApproved = true,
                    approvedPlan = plan
                )
            )
        }
    }

    fun dismissPlan() {
        runtime.value = runtime.value.copy(planProposal = null, pausedCheckpointId = null, pausedReason = null)
    }

    fun selectClarification(option: String, uiLanguage: AppLanguage) {
        val empId = activeEmployeeId.value ?: return
        val rt = agentRuntime ?: return
        val cpId = runtime.value.pausedCheckpointId ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val emp = uiState.value.employee ?: organizationRepository.getEmployee(empId) ?: return@launch
            runtime.value = runtime.value.copy(pendingClarification = null)
            launchAgentRun(
                rt = rt,
                spec = RunSpec(
                    employee = emp,
                    goal = "",
                    mode = RunMode.DM,
                    replyLanguageHint = if (uiLanguage == AppLanguage.AR) "ar" else "en",
                    resumeCheckpointId = cpId,
                    clarificationDefaultSelected = option
                )
            )
        }
    }

    fun continueWithoutRuntime(uiLanguage: AppLanguage) {
        val empId = activeEmployeeId.value ?: return
        val rt = agentRuntime ?: return
        val cpId = runtime.value.pausedCheckpointId ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val emp = uiState.value.employee ?: organizationRepository.getEmployee(empId) ?: return@launch
            runtime.value = runtime.value.copy(runtimeOfflineReason = null)
            launchAgentRun(
                rt = rt,
                spec = RunSpec(
                    employee = emp,
                    goal = "",
                    mode = RunMode.DM,
                    replyLanguageHint = if (uiLanguage == AppLanguage.AR) "ar" else "en",
                    resumeCheckpointId = cpId,
                    continueWithoutRuntime = true
                )
            )
        }
    }

    fun decideApproval(decision: ApprovalDecision, uiLanguage: AppLanguage) {
        val pending = runtime.value.pendingApproval ?: return
        val empId = activeEmployeeId.value ?: return
        val runId = runtime.value.activeRunId ?: pending.checkpointId
        viewModelScope.launch {
            when (decision) {
                ApprovalDecision.ApproveOnce -> {
                    resumeCheckpoint(uiLanguage, approvePending = true)
                }
                ApprovalDecision.ApproveThisRun -> {
                    hookEngine?.approveForRun(runId, pending.callSignature)
                    resumeCheckpoint(uiLanguage, approvePending = true)
                }
                ApprovalDecision.ApproveAlwaysPattern -> {
                    hookEngine?.recordAlwaysAllowPattern(pending.preview.ifBlank { pending.callSignature })
                    resumeCheckpoint(uiLanguage, approvePending = true)
                }
                is ApprovalDecision.Deny -> {
                    hookEngine?.recordUserDenial(
                        runId = runId,
                        projectId = null,
                        taskId = null,
                        employeeId = empId,
                        toolName = pending.tool,
                        reason = decision.reason
                    )
                    dismissApproval()
                    runtime.value = runtime.value.copy(errorMessage = "Denied: ${decision.reason}")
                }
            }
        }
    }

    fun resumeCheckpoint(uiLanguage: AppLanguage, approvePending: Boolean = false) {
        val empId = activeEmployeeId.value ?: return
        val rt = agentRuntime ?: return
        val pending = runtime.value.pendingApproval
        val cpId = pending?.checkpointId ?: runtime.value.pausedCheckpointId ?: return
        activeJob?.cancel()
        activeJob = viewModelScope.launch {
            val emp = uiState.value.employee ?: organizationRepository.getEmployee(empId) ?: return@launch
            val approvedSigs = if (approvePending && pending != null) setOf(pending.callSignature) else emptySet()
            launchAgentRun(
                rt = rt,
                spec = RunSpec(
                    employee = emp,
                    goal = "",
                    mode = RunMode.DM,
                    replyLanguageHint = if (uiLanguage == AppLanguage.AR) "ar" else "en",
                    resumeCheckpointId = cpId,
                    approvedCallSignatures = approvedSigs
                )
            )
        }
    }

    fun dismissApproval() {
        runtime.value = runtime.value.copy(pendingApproval = null, pausedCheckpointId = null, pausedReason = null)
    }

    private suspend fun launchAgentRun(rt: AgentRuntime, spec: RunSpec) {
        runtime.value = runtime.value.copy(
            activeRunId = spec.runId,
            streamingBuffer = "",
            isStreaming = true,
            fallbackActivated = false,
            steps = emptyList(),
            pausedCheckpointId = null,
            pausedReason = null,
            pendingApproval = null,
            planProposal = null,
            pendingClarification = null,
            runtimeOfflineReason = null,
            errorMessage = null
        )

        val buffer = StringBuilder()
        val emp = spec.employee
        try {
            rt.run(spec).collect { ev ->
                when (ev) {
                    is AgentEvent.Thought -> {
                        val card = AgentStepCard(
                            id = "thought_${ev.step}_${UUID.randomUUID().toString().take(6)}",
                            step = ev.step,
                            kind = "THOUGHT",
                            title = "Thought (step ${ev.step})",
                            outputPreview = ev.text
                        )
                        runtime.value = runtime.value.copy(steps = runtime.value.steps + card)
                    }
                    is AgentEvent.ToolStarted -> {
                        val card = AgentStepCard(
                            id = ev.callId,
                            step = ev.step,
                            kind = "TOOL",
                            title = ev.tool,
                            argumentsJson = ev.argumentsJson,
                            isRunning = true
                        )
                        runtime.value = runtime.value.copy(steps = runtime.value.steps + card)
                    }
                    is AgentEvent.ToolFinished -> {
                        val updated = runtime.value.steps.map { existing ->
                            if (existing.id == ev.callId) {
                                existing.copy(
                                    isRunning = false,
                                    success = ev.success,
                                    durationMs = ev.durationMs,
                                    outputPreview = ev.outputPreview,
                                    offloadedPath = ev.offloadedPath
                                )
                            } else existing
                        }
                        runtime.value = runtime.value.copy(steps = updated)
                    }
                    is AgentEvent.TextDelta -> {
                        buffer.append(ev.text)
                        runtime.value = runtime.value.copy(streamingBuffer = buffer.toString())
                    }
                    is AgentEvent.TodoUpdated -> {
                        runtime.value = runtime.value.copy(todos = ev.items)
                    }
                    is AgentEvent.ContextStats -> {
                        runtime.value = runtime.value.copy(
                            estimatedContextTokens = ev.estimatedTokens,
                            contextWindowTokens = ev.contextWindow,
                            lastCostUsd = ev.totalCostUsd,
                            cacheHitPercent = ev.cacheHitPercent
                        )
                    }
                    is AgentEvent.NeedsApproval -> {
                        runtime.value = runtime.value.copy(
                            pendingApproval = PendingApprovalUi(
                                checkpointId = ev.checkpointId,
                                callSignature = ev.callSignature,
                                tool = ev.tool,
                                reason = ev.reason,
                                preview = ev.preview
                            ),
                            pausedCheckpointId = ev.checkpointId,
                            pausedReason = ev.reason
                        )
                    }
                    is AgentEvent.Checkpoint -> {
                        runtime.value = runtime.value.copy(
                            pausedCheckpointId = ev.checkpointId,
                            pausedReason = ev.reason
                        )
                    }
                    is AgentEvent.Paused -> {
                        runtime.value = runtime.value.copy(
                            isStreaming = false,
                            pausedCheckpointId = ev.checkpointId,
                            pausedReason = ev.reason,
                            runtimeOfflineReason = if (ev.runtimeOffline) ev.reason else null
                        )
                    }
                    is AgentEvent.Completed -> {
                        val textToSave = ev.finalAnswer.ifBlank { buffer.toString() }.trim()
                        if (textToSave.isNotEmpty()) {
                            collaborationDao.insertMessage(
                                MessageEntity(
                                    id = UUID.randomUUID().toString(),
                                    scope = MessageScope.DM,
                                    scopeId = emp.id,
                                    authorId = emp.id,
                                    content = textToSave,
                                    createdAt = System.currentTimeMillis()
                                )
                            )
                        }
                        runtime.value = runtime.value.copy(
                            activeModelId = ev.modelUsed,
                            fallbackActivated = ev.usedFallback,
                            lastInTokens = ev.totalInTokens,
                            lastOutTokens = ev.totalOutTokens,
                            lastCostUsd = ev.totalCostUsd,
                            streamingBuffer = "",
                            isStreaming = false
                        )
                    }
                    is AgentEvent.PlanProposed -> {
                        runtime.value = runtime.value.copy(
                            planProposal = ev.plan,
                            pausedCheckpointId = ev.checkpointId,
                            pausedReason = "Plan ready: ${ev.plan.title}"
                        )
                    }
                    is AgentEvent.NeedsClarification -> {
                        runtime.value = runtime.value.copy(
                            pendingClarification = PendingClarificationUi(
                                checkpointId = ev.checkpointId,
                                question = ev.question,
                                options = ev.options,
                                defaultOption = ev.defaultOption,
                                patienceSeconds = ev.patienceSeconds
                            ),
                            pausedCheckpointId = ev.checkpointId,
                            pausedReason = ev.question
                        )
                    }
                    is AgentEvent.Failed -> {
                        runtime.value = runtime.value.copy(
                            streamingBuffer = "",
                            isStreaming = false,
                            errorMessage = ev.reason
                        )
                    }
                }
            }
        } finally {
            runtime.value = runtime.value.copy(isStreaming = false, streamingBuffer = "")
        }
    }

    fun stopStreaming() {
        activeJob?.cancel()
        activeJob = null
        runtime.value = runtime.value.copy(isStreaming = false)
    }

    fun clearHistory() {
        val empId = activeEmployeeId.value ?: return
        stopStreaming()
        viewModelScope.launch {
            collaborationDao.clearMessages(MessageScope.DM, empId)
            runtime.value = DmRuntimeState()
        }
    }
}
