package com.example.domain.engine

import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.ChangeRequestImpactDto
import com.example.domain.models.ChatMessage
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.MessageScope
import com.example.domain.models.ModelRoute
import com.example.domain.models.Part
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ProjectStatus
import com.example.domain.models.ResolvedEmployeeRoutes
import com.example.domain.models.StreamEvent
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProviderRepository
import com.example.domain.usecases.EmployeeModelResolver
import com.example.domain.usecases.FallbackLlmExecutor
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID
import kotlin.coroutines.coroutineContext

sealed class TurnOutcome {
    data class Success(val resultJson: String, val toolTraceJson: String) : TurnOutcome()
    data class Failed(val reason: String) : TurnOutcome()
    data class Paused(val reason: String, val forBudget: Boolean) : TurnOutcome()
}

@Serializable
private data class StructuredFallbackAction(
    val action: String = "",
    val tool: String = "",
    val arguments: kotlinx.serialization.json.JsonObject? = null,
    val answer: String = ""
)

/**
 * Multi-step agent turn loop per Sections 6 and 10:
 * - Assembles prompt in strict Section 6 order
 * - Supports native tool calling AND structured-prompt fallback for non-tool-calling models
 * - Enforces configurable max steps (default 12), loop detection (3 identical calls/outputs -> halt),
 *   Utility-Model history compaction, per-employee/project budget caps, and untrusted envelope wrapping
 */
class AgentTurnLoop(
    private val database: AppDatabase,
    private val organizationRepository: OrganizationRepository,
    private val providerRepository: ProviderRepository,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor,
    private val toolExecutor: AgentToolExecutor = EmptyToolExecutor(),
    private val skillManager: SkillManager? = null,
    private val hermesMemoryEngine: HermesMemoryEngine? = null,
    private val operationRecorder: OperationEventRecorder? = null,
    private val rewardManager: EmployeeRewardManager? = null
) {
    companion object {
        const val KEY_MAX_STEPS_PER_TASK = "limit_max_steps_per_task"
        const val KEY_PER_EMPLOYEE_CAP_USD = "limit_per_employee_usd"
        const val KEY_PER_TASK_CAP_USD = "limit_per_task_usd"
        const val KEY_DAILY_SPEND_CAP_USD = "limit_daily_spend_usd"
        const val KEY_COMPANY_PAUSED = "company_paused"
        const val KEY_PROJECT_PAUSED_PREFIX = "project_paused_"
        const val DEFAULT_MAX_STEPS = 40
        const val DEFAULT_PER_EMPLOYEE_CAP_USD = 5.00
        const val DEFAULT_PER_TASK_CAP_USD = 3.00
        const val DEFAULT_DAILY_SPEND_CAP_USD = 25.00
        const val LOOP_REPEAT_THRESHOLD = 3
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun executeTask(
        project: ProjectEntity,
        task: TaskEntity
    ): TurnOutcome {
        val ownerId = task.ownerId
            ?: return TurnOutcome.Failed("Task '${task.title}' has no assigned ownerId.")
        val employee = organizationRepository.getEmployee(ownerId)
            ?: return TurnOutcome.Failed("Assigned specialist '$ownerId' was not found.")
        if (employee.status != EmployeeStatus.ACTIVE) {
            return TurnOutcome.Failed("Assigned specialist '${employee.name}' is ${employee.status}, not ACTIVE.")
        }

        verifyScopeAlignment(project, task)?.let { blockReason ->
            return TurnOutcome.Failed(blockReason)
        }

        val allowedTools = toolExecutor.getAllowedTools(employee, project.id)
        val routes = modelResolver.resolveForContext(
            employeeId = employee.id,
            projectId = project.id,
            taskId = task.id,
            departmentId = employee.departmentId,
            requireTools = allowedTools.isNotEmpty()
        )
        if (routes.primary == null && routes.fallback == null) {
            return TurnOutcome.Failed("No enabled LLM provider/model configured for ${employee.name}.")
        }

        val providers = providerRepository.observeProviders().first()
        val primaryRoute = routes.primary ?: routes.fallback!!
        val modelMeta = providers
            .firstOrNull { it.provider.id == primaryRoute.providerId }
            ?.models
            ?.firstOrNull { it.entity.modelId == primaryRoute.modelId }
        val contextWindow = modelMeta?.capabilities?.contextWindow ?: 32_000
        var supportsToolCalling = modelMeta?.capabilities?.toolCalling ?: false
        var useStructuredFallback = allowedTools.isNotEmpty() && !supportsToolCalling

        val handbook = organizationRepository.getCompanyHandbook()
        val memories = organizationRepository.getRelevantMemories(
            employeeId = employee.id,
            query = "${task.title} ${task.description}",
            limit = 5
        )
        val hermesEnabled = database.storageDao().getSetting(com.example.data.tools.RoleScopedToolExecutor.KEY_HERMES_BRAIN_ENABLED) != "false"
        val selectedSkills = if (hermesEnabled && skillManager != null) {
            skillManager.selectRelevantSkills("${task.title} ${task.description} ${employee.title}", limit = 2)
        } else emptyList()
        val memorySnapshot = if (hermesEnabled && hermesMemoryEngine != null) {
            hermesMemoryEngine.getSnapshot()
        } else null

        if (selectedSkills.isNotEmpty()) {
            operationRecorder?.recordInstant(
                category = "SKILL",
                projectId = project.id,
                taskId = task.id,
                employeeId = employee.id,
                title = "${employee.name} activated ${selectedSkills.size} skill(s)",
                detail = selectedSkills.joinToString(", ") { "${it.name} (${it.category})" },
                status = "SUCCESS",
                mirrorToAudit = true
            )
        }
        val turnOpStarted = System.currentTimeMillis()
        val turnOpId = operationRecorder?.startOperation(
            category = "TURN",
            projectId = project.id,
            taskId = task.id,
            employeeId = employee.id,
            title = "${employee.name}: ${task.title}",
            detail = "Model=${primaryRoute.modelId}, tools=${allowedTools.size}, skills=${selectedSkills.size}"
        )

        val briefAndPlanSummary = buildBriefAndPlanSummary(project)
        val depOutputs = loadDependencyOutputs(project.id, task.id)
        val priorReviews = if (task.reworkCount > 0) {
            database.collaborationDao().getReviewsForTask(task.id).filter { it.verdict != "PASS" }
        } else emptyList()
        val taskAndCriteria = buildString {
            appendLine("Task ID: ${task.id}")
            appendLine("Title: ${task.title}")
            appendLine("Description: ${task.description}")
            appendLine("Risk Level: ${task.riskLevel}")
            append("Acceptance Criteria: ${task.acceptanceCriteria}")
            if (task.reworkCount > 0 || !task.blockedReason.isNullOrBlank() || priorReviews.isNotEmpty()) {
                appendLine()
                appendLine("REWORK REQUIRED / CORRECTIVE FEEDBACK (Attempt #${task.reworkCount + 1}):")
                if (!task.blockedReason.isNullOrBlank()) {
                    appendLine("- Feedback: ${task.blockedReason}")
                }
                priorReviews.take(3).forEach { rev ->
                    appendLine("- ${rev.tier.name} Review (${String.format(java.util.Locale.US, "%.1f", rev.average)}/10): fixes=${rev.fixesJson}")
                }
                append("Address every listed issue with verified tool outputs and concrete files.")
            }
        }

        val maxSteps = database.storageDao().getSetting(KEY_MAX_STEPS_PER_TASK)
            ?.toIntOrNull()?.coerceIn(1, 200) ?: DEFAULT_MAX_STEPS
        val perEmployeeCap = database.storageDao().getSetting(KEY_PER_EMPLOYEE_CAP_USD)
            ?.toDoubleOrNull()?.coerceAtLeast(0.01) ?: DEFAULT_PER_EMPLOYEE_CAP_USD
        val perTaskCap = database.storageDao().getSetting(KEY_PER_TASK_CAP_USD)
            ?.toDoubleOrNull()?.coerceAtLeast(0.01) ?: DEFAULT_PER_TASK_CAP_USD
        val dailyCap = database.storageDao().getSetting(KEY_DAILY_SPEND_CAP_USD)
            ?.toDoubleOrNull()?.coerceAtLeast(0.05) ?: DEFAULT_DAILY_SPEND_CAP_USD
        val priorTaskCost = task.resultJson?.let { raw ->
            runCatching { json.decodeFromString<TaskResultPayload>(raw).totalCostUsd }.getOrNull()
                ?: runCatching {
                    val obj = json.parseToJsonElement(raw) as? kotlinx.serialization.json.JsonObject
                    (obj?.get("totalCostUsd") as? kotlinx.serialization.json.JsonPrimitive)?.content?.toDoubleOrNull()
                }.getOrNull()
        } ?: 0.0

        val history = mutableListOf<ChatMessage>(
            ChatMessage(
                role = MessageRole.USER,
                parts = listOf(Part.Text("Execute task '${task.title}' strictly following all handbook rules and acceptance criteria."))
            )
        )
        val traceEntries = mutableListOf<ToolCallTraceEntry>()
        val accumulatedThoughts = mutableListOf<String>()
        val toolSignatureCounts = mutableMapOf<String, Int>()
        val outputCounts = mutableMapOf<String, Int>()
        var totalIn = 0
        var totalOut = 0
        var totalCost = 0.0
        var lastModelUsed = primaryRoute.modelId
        var usedAnyFallback = false
        val downgradedToolRoutes = mutableSetOf<ModelRoute>()
        var validationRepairCount = 0
        var turnOpStatus = "FAILED"
        var turnOpDetail = "Turn interrupted"

        try {
        for (step in 1..maxSteps) {
            coroutineContext.ensureActive()

            if (isExecutionPaused(project.id)) {
                turnOpStatus = "WARNING"
                turnOpDetail = "Execution paused by Chairman."
                return TurnOutcome.Paused("Execution paused by Chairman.", forBudget = false)
            }

            // Re-resolve routes before each step so mid-run switches (top-bar chip / slash commands) take effect cleanly
            val stepRoutes = modelResolver.resolveForContext(
                employeeId = employee.id,
                projectId = project.id,
                taskId = task.id,
                departmentId = employee.departmentId,
                requireTools = allowedTools.isNotEmpty()
            ).takeIf { it.primary != null || it.fallback != null } ?: routes
            val stepPrimaryRoute = stepRoutes.primary ?: stepRoutes.fallback!!
            val liveProviders = providerRepository.observeProviders().first()
            val stepModelMeta = liveProviders
                .firstOrNull { it.provider.id == stepPrimaryRoute.providerId }
                ?.models
                ?.firstOrNull { it.entity.modelId == stepPrimaryRoute.modelId }
            val stepContextWindow = stepModelMeta?.capabilities?.contextWindow ?: contextWindow
            val downgradeExpired = stepModelMeta?.capabilities?.toolCalling == false &&
                stepModelMeta.capabilities.probeSummary?.startsWith("auto-downgraded") == true &&
                ToolCapabilityClassifier.isDowngradeExpired(stepModelMeta.capabilities.lastProbedAt)
            val stepSupportsTools = ((stepModelMeta?.capabilities?.toolCalling ?: supportsToolCalling) || downgradeExpired) &&
                stepPrimaryRoute !in downgradedToolRoutes
            val stepUseStructuredFallback = allowedTools.isNotEmpty() && !stepSupportsTools

            // Enforce daily, project, per-task, and per-employee budget caps unless disabled in Settings
            val budgetCapsEnabled = database.storageDao().getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_BUDGET_CAPS_ENABLED) != "false"
            if (budgetCapsEnabled) {
                val dayStartMs = startOfTodayUtcMs()
                val dailySpend = database.storageDao().getSpendSinceUsd(dayStartMs)
                if (dailySpend >= dailyCap) {
                    return TurnOutcome.Paused(
                        reason = "Daily spend cap ($${String.format(java.util.Locale.US, "%.2f", dailyCap)}) reached ($${String.format(java.util.Locale.US, "%.4f", dailySpend)} spent today).",
                        forBudget = true
                    )
                }
                val projSpend = database.storageDao().getProjectSpendUsd(project.id)
                if (project.budgetCapUsd > 0.0 && projSpend >= project.budgetCapUsd) {
                    return TurnOutcome.Paused(
                        reason = "Project budget cap ($${String.format(java.util.Locale.US, "%.2f", project.budgetCapUsd)}) reached (spent $${String.format(java.util.Locale.US, "%.4f", projSpend)}).",
                        forBudget = true
                    )
                }
                val taskSpendSoFar = priorTaskCost + totalCost
                if (taskSpendSoFar >= perTaskCap) {
                    return TurnOutcome.Paused(
                        reason = "Per-task budget cap ($${String.format(java.util.Locale.US, "%.2f", perTaskCap)}) reached on '${task.title}' (spent $${String.format(java.util.Locale.US, "%.4f", taskSpendSoFar)}).",
                        forBudget = true
                    )
                }
                val empSpend = database.storageDao().getEmployeeProjectSpendUsd(project.id, employee.id)
                if (empSpend >= perEmployeeCap) {
                    return TurnOutcome.Paused(
                        reason = "Per-employee budget cap ($${String.format(java.util.Locale.US, "%.2f", perEmployeeCap)}) reached for ${employee.name} (spent $${String.format(java.util.Locale.US, "%.4f", empSpend)}).",
                        forBudget = true
                    )
                }
            }

            // Context-window-aware compaction at >= 70% capacity (replaces arbitrary history.size > 6)
            val approxPinned = PromptAssembler.approxTokens(handbook) +
                PromptAssembler.approxTokens(employee.rolePrompt) +
                PromptAssembler.approxTokens(taskAndCriteria)
            if (ContextManager.shouldCompact(approxPinned, history, stepContextWindow) && history.size > ContextManager.VERBATIM_TAIL_MESSAGES) {
                compactHistoryInPlace(history, stepRoutes)
            }

            val assembled = PromptAssembler.assemble(
                PromptAssemblyRequest(
                    companyHandbook = handbook,
                    employee = employee,
                    relevantMemories = memories,
                    projectBriefAndPlanSummary = briefAndPlanSummary,
                    currentTaskAndCriteria = taskAndCriteria,
                    dependencyOutputs = depOutputs,
                    allowedTools = allowedTools,
                    includeOutputTemplate = !stepUseStructuredFallback,
                    useStructuredToolFallback = stepUseStructuredFallback,
                    replyLanguageHint = project.language,
                    contextWindowTokens = stepContextWindow,
                    historyMessages = history,
                    budgets = PromptSectionBudgets.scaledForContextWindow(stepContextWindow),
                    relevantSkills = selectedSkills,
                    hermesMemorySnapshot = memorySnapshot,
                    employeeRewards = rewardManager?.getBadgeTitlesForPrompt(employee.id).orEmpty()
                )
            )

            val requestMessages = listOf(
                ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(assembled.systemPrompt)))
            ) + assembled.retainedHistory

            val textBuffer = StringBuilder()
            val emittedToolCalls = mutableListOf<Part.ToolCall>()
            var stepInTokens = 0
            var stepOutTokens = 0
            var stepCost = 0.0
            var stepError: String? = null
            var stepFinishReason: String? = null
            var activeRouteForStep = stepPrimaryRoute

            fallbackExecutor.execute(
                routes = stepRoutes,
                requestFactory = { route ->
                    LlmRequest(
                        model = route.modelId,
                        messages = requestMessages,
                        tools = if (stepUseStructuredFallback) emptyList() else allowedTools,
                        temperature = stepRoutes.temperature
                    )
                },
                onRouteActivated = { route, fallbackUsed ->
                    activeRouteForStep = route
                    lastModelUsed = route.modelId
                    if (fallbackUsed) usedAnyFallback = true
                }
            ).collect { event ->
                when (event) {
                    is StreamEvent.TextDelta -> textBuffer.append(event.text)
                    is StreamEvent.ToolCall -> emittedToolCalls.add(
                        Part.ToolCall(
                            id = event.id,
                            name = event.name,
                            argumentsJson = event.argumentsJson
                        )
                    )
                    is StreamEvent.Usage -> {
                        stepInTokens = event.inTokens
                        stepOutTokens = event.outTokens
                        stepCost = event.costUsd
                    }
                    is StreamEvent.Error -> stepError = event.message
                    is StreamEvent.Done -> stepFinishReason = event.finishReason
                }
            }

            if (stepInTokens > 0 || stepOutTokens > 0 || stepCost > 0.0) {
                val effectiveStepCost = if (stepCost > 0.0) {
                    stepCost
                } else {
                    val activeProv = liveProviders.firstOrNull { it.provider.id == activeRouteForStep.providerId }?.provider
                    val activeModel = liveProviders.firstOrNull { it.provider.id == activeRouteForStep.providerId }
                        ?.models?.firstOrNull { it.entity.modelId == activeRouteForStep.modelId }?.entity
                    val pricing = com.example.data.providers.ModelPricingCatalog.resolveDefaults(
                        baseUrl = activeProv?.baseUrl.orEmpty(),
                        modelId = activeRouteForStep.modelId,
                        requestedInPrice = activeModel?.inputPricePer1M ?: 0.0,
                        requestedOutPrice = activeModel?.outputPricePer1M ?: 0.0,
                        requestedCaps = stepModelMeta?.capabilities ?: com.example.domain.models.ProviderCapabilities()
                    )
                    com.example.data.providers.ModelPricingCatalog.estimateCostUsd(
                        inTokens = stepInTokens,
                        outTokens = stepOutTokens,
                        inPricePer1M = pricing.inputPricePer1M,
                        outPricePer1M = pricing.outputPricePer1M
                    )
                }
                totalIn += stepInTokens
                totalOut += stepOutTokens
                totalCost += effectiveStepCost
                providerRepository.recordUsage(
                    employeeId = employee.id,
                    projectId = project.id,
                    providerId = activeRouteForStep.providerId,
                    model = activeRouteForStep.modelId,
                    inTokens = stepInTokens,
                    outTokens = stepOutTokens,
                    costUsd = effectiveStepCost
                )
                val updatedTotalProjSpend = database.storageDao().getProjectSpendUsd(project.id)
                val currentProj = database.projectDao().getProject(project.id)
                if (currentProj != null) {
                    database.projectDao().upsertProject(currentProj.copy(spentUsd = updatedTotalProjSpend))
                }
            }

            val rawStepText = textBuffer.toString().trim()
            if (stepError != null && rawStepText.isEmpty() && emittedToolCalls.isEmpty()) {
                // Auto-downgrade toolCalling capability when native tool parameter is rejected by endpoint/model
                if (!stepUseStructuredFallback && allowedTools.isNotEmpty() && isNativeToolUnsupportedError(stepError!!)) {
                    autoDowngradeToolCapability(activeRouteForStep, stepError!!)
                    downgradedToolRoutes.add(activeRouteForStep)
                    supportsToolCalling = false
                    useStructuredFallback = true
                    usedAnyFallback = true
                    continue
                }
                return TurnOutcome.Failed("Provider call failed on step $step: $stepError")
            }

            if (emittedToolCalls.isEmpty() && ToolCapabilityClassifier.isLengthStopReason(stepFinishReason) && validationRepairCount < 3) {
                validationRepairCount++
                history.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text(rawStepText))))
                history.add(
                    ChatMessage(
                        MessageRole.USER,
                        listOf(Part.Text("Output was cut off at the token limit. Continue cleanly from where you stopped (use file.write with append=true if writing a large file)."))
                    )
                )
                continue
            }

            // Resolve tool calls (native OR deterministic structured-output parser, even if native model printed JSON)
            val parsedStructured = if (emittedToolCalls.isEmpty()) {
                StructuredToolCallParser.parseAndValidate(rawStepText, step, allowedTools)
            } else {
                StructuredParseOutcome.NotStructured
            }

            if (parsedStructured is StructuredParseOutcome.ValidationError && validationRepairCount < 2) {
                validationRepairCount++
                history.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text(rawStepText))))
                history.add(
                    ChatMessage(
                        MessageRole.USER,
                        listOf(
                            Part.Text(
                                "Tool call validation failed: ${parsedStructured.message} " +
                                    "Output valid JSON: {\"action\":\"tool_call\",\"tool\":\"...\",\"arguments\":{...}} or {\"action\":\"final\",\"answer\":\"...\"}."
                            )
                        )
                    )
                )
                continue
            }

            val resolvedCalls = when {
                emittedToolCalls.isNotEmpty() -> emittedToolCalls
                parsedStructured is StructuredParseOutcome.ToolCalls -> parsedStructured.calls
                else -> emptyList()
            }

            if (resolvedCalls.isNotEmpty()) {
                // Loop detection on tool calls
                for (call in resolvedCalls) {
                    val sig = "${call.name.trim()}:${call.argumentsJson.trim()}"
                    val count = (toolSignatureCounts[sig] ?: 0) + 1
                    toolSignatureCounts[sig] = count
                    if (count >= LOOP_REPEAT_THRESHOLD) {
                        return TurnOutcome.Failed(
                            "Loop detected: tool '${call.name}' repeated $LOOP_REPEAT_THRESHOLD times with identical arguments."
                        )
                    }
                }

                val (extractedThought, _) = extractThoughtBlock(rawStepText)
                val currentStepThought = extractedThought ?: if (resolvedCalls.isNotEmpty() && rawStepText.isNotBlank()) {
                    rawStepText.take(800)
                } else null

                if (!currentStepThought.isNullOrBlank()) {
                    accumulatedThoughts.add(currentStepThought)
                    operationRecorder?.recordInstant(
                        category = "THOUGHT",
                        projectId = project.id,
                        taskId = task.id,
                        employeeId = employee.id,
                        title = "${employee.name} (تفكير وتخطيط)",
                        detail = currentStepThought.take(500),
                        status = "SUCCESS"
                    )
                }

                val assistantParts = buildList {
                    if (rawStepText.isNotEmpty()) add(Part.Text(rawStepText))
                    if (emittedToolCalls.isNotEmpty()) addAll(resolvedCalls)
                }
                history.add(ChatMessage(MessageRole.ASSISTANT, assistantParts))

                val toolResultParts = mutableListOf<Part>()
                val useTextToolResult = stepUseStructuredFallback || emittedToolCalls.isEmpty()
                for (call in resolvedCalls) {
                    val startMs = System.currentTimeMillis()
                    val outcome = toolExecutor.executeTool(project.id, task.id, employee, call)
                    val elapsedMs = (System.currentTimeMillis() - startMs).coerceAtLeast(0L)
                    traceEntries.add(
                        ToolCallTraceEntry(
                            step = step,
                            tool = call.name,
                            source = outcome.source,
                            argumentsJson = call.argumentsJson,
                            durationMs = elapsedMs,
                            success = outcome.success,
                            outputPreview = outcome.content.take(400),
                            thought = currentStepThought
                        )
                    )
                    val toolContentWithGuidance = if (outcome.success) {
                        outcome.content
                    } else {
                        operationRecorder?.recordInstant(
                            category = "TOOL",
                            projectId = project.id,
                            taskId = task.id,
                            employeeId = employee.id,
                            title = "${employee.name}: تشخيص وحل خطأ في ${call.name}",
                            detail = "Error: ${outcome.content.take(180)} -> Problem-solving mindset activated",
                            status = "WARNING"
                        )
                        buildString {
                            appendLine(outcome.content)
                            appendLine()
                            appendLine("[PROBLEM-SOLVING PROTOCOL]: Tool execution failed. Think critically to diagnose the root cause: use `web.search` to research technical error details, inspect files via `file.read`/`workspace.read`, or invent/patch code via `file.write` or execute a terminal command via `termux.exec` to solve the problem and complete the task.")
                        }
                    }
                    val wrapped = UntrustedEnvelope.wrap(call.name, outcome.source, toolContentWithGuidance)
                    if (useTextToolResult) {
                        toolResultParts.add(Part.Text(wrapped))
                    } else {
                        toolResultParts.add(
                            Part.ToolResult(
                                toolCallId = call.id,
                                name = call.name,
                                content = wrapped,
                                isError = !outcome.success
                            )
                        )
                    }
                }
                val resultRole = if (useTextToolResult) MessageRole.USER else MessageRole.TOOL
                history.add(ChatMessage(resultRole, toolResultParts))
                continue
            }

            // Final answer path
            val (extractedThoughtAtEnd, cleanFinalRaw) = extractThoughtBlock(rawStepText)
            if (!extractedThoughtAtEnd.isNullOrBlank() && extractedThoughtAtEnd !in accumulatedThoughts) {
                accumulatedThoughts.add(extractedThoughtAtEnd)
                operationRecorder?.recordInstant(
                    category = "THOUGHT",
                    projectId = project.id,
                    taskId = task.id,
                    employeeId = employee.id,
                    title = "${employee.name} (تفكير نهائي)",
                    detail = extractedThoughtAtEnd.take(500),
                    status = "SUCCESS"
                )
            }
            val finalAnswer = when (parsedStructured) {
                is StructuredParseOutcome.FinalAnswer -> parsedStructured.answer
                else -> extractStructuredFinalAnswer(cleanFinalRaw.ifBlank { rawStepText }, useStructuredFallback)
            }
            if (finalAnswer.isBlank()) {
                return TurnOutcome.Failed("Model produced empty output on step $step.")
            }
            val outCount = (outputCounts[finalAnswer] ?: 0) + 1
            outputCounts[finalAnswer] = outCount
            if (outCount >= LOOP_REPEAT_THRESHOLD) {
                return TurnOutcome.Failed("Loop detected: identical output repeated $LOOP_REPEAT_THRESHOLD times.")
            }

            val payload = TaskResultPayload(
                summary = finalAnswer.lineSequence().firstOrNull { it.isNotBlank() }?.take(200) ?: finalAnswer.take(200),
                rawOutput = finalAnswer,
                modelUsed = lastModelUsed,
                usedFallback = usedAnyFallback,
                stepsTaken = step,
                totalInTokens = totalIn,
                totalOutTokens = totalOut,
                totalCostUsd = totalCost,
                thoughts = accumulatedThoughts
            )
            if (hermesEnabled) {
                if (selectedSkills.isNotEmpty()) {
                    skillManager?.recordSkillUsage(selectedSkills.map { it.id }, success = true)
                }
                skillManager?.maybeExtractSkillAfterTask(
                    projectId = project.id,
                    taskId = task.id,
                    taskTitle = task.title,
                    taskDescription = task.description,
                    employee = employee,
                    stepsTaken = step,
                    traceEntries = traceEntries,
                    finalSummary = payload.summary
                )
                hermesMemoryEngine?.onTaskCompletedNudge(
                    projectId = project.id,
                    taskId = task.id,
                    taskTitle = task.title,
                    employee = employee,
                    summary = payload.summary,
                    projectLanguage = project.language
                )
            }
            rewardManager?.evaluateAndAward(
                employee = employee,
                projectId = project.id,
                taskId = task.id,
                stepsTaken = step,
                traceEntries = traceEntries,
                hasHadFailures = task.reworkCount > 0,
                generatedDoc = traceEntries.any { it.argumentsJson.contains(".pdf", ignoreCase = true) }
            )
            turnOpStatus = "SUCCESS"
            turnOpDetail = "Completed in $step step(s), ${traceEntries.size} tool call(s) — ${payload.summary.take(200)}"
            return TurnOutcome.Success(
                resultJson = json.encodeToString(payload),
                toolTraceJson = json.encodeToString(traceEntries)
            )
        }

        if (selectedSkills.isNotEmpty() && hermesEnabled) {
            skillManager?.recordSkillUsage(selectedSkills.map { it.id }, success = false)
        }
        turnOpStatus = "FAILED"
        turnOpDetail = "Exceeded max step limit ($maxSteps)"
        return TurnOutcome.Failed("Task exceeded max step limit ($maxSteps) without producing a final answer.")
        } finally {
            if (turnOpId != null) {
                kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                    operationRecorder?.finishOperation(
                        id = turnOpId,
                        category = "TURN",
                        projectId = project.id,
                        taskId = task.id,
                        employeeId = employee.id,
                        title = "${employee.name}: ${task.title}",
                        detail = turnOpDetail,
                        status = turnOpStatus,
                        durationMs = (System.currentTimeMillis() - turnOpStarted).coerceAtLeast(0L)
                    )
                }
            }
        }
    }

    private fun startOfTodayUtcMs(): Long {
        val cal = java.util.Calendar.getInstance()
        cal.set(java.util.Calendar.HOUR_OF_DAY, 0)
        cal.set(java.util.Calendar.MINUTE, 0)
        cal.set(java.util.Calendar.SECOND, 0)
        cal.set(java.util.Calendar.MILLISECOND, 0)
        return cal.timeInMillis
    }

    private fun isNativeToolUnsupportedError(errorMessage: String): Boolean =
        ToolCapabilityClassifier.isExplicitNativeToolUnsupportedError(errorMessage)

    private suspend fun autoDowngradeToolCapability(route: ModelRoute, errorDetail: String) {
        val providers = providerRepository.observeProviders().first()
        val model = providers.firstOrNull { it.provider.id == route.providerId }
            ?.models?.firstOrNull { it.entity.modelId == route.modelId }
            ?: return
        if (!model.capabilities.toolCalling) return
        val updatedCaps = model.capabilities.copy(
            toolCalling = false,
            lastProbedAt = System.currentTimeMillis(),
            probeSummary = "auto-downgraded: tools=structured-fallback"
        )
        providerRepository.saveModel(
            providerId = route.providerId,
            modelId = route.modelId,
            capabilities = updatedCaps,
            inputPricePer1M = model.entity.inputPricePer1M,
            outputPricePer1M = model.entity.outputPricePer1M
        )
        database.storageDao().insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "agent_turn_loop",
                action = "CAPABILITY_AUTO_UPDATED",
                detail = "Switched ${route.providerId}/${route.modelId} toolCalling=false after native tool error: ${errorDetail.take(160)}",
                createdAt = System.currentTimeMillis()
            )
        )
    }

    private suspend fun verifyScopeAlignment(
        project: ProjectEntity,
        task: TaskEntity
    ): String? {
        val latestProj = database.projectDao().getProject(project.id) ?: project
        if (!latestProj.planLocked) return null
        if (task.id.contains("_sub_")) return null
        val plan = latestProj.planJson?.let { raw ->
            runCatching { json.decodeFromString<ProjectPlanDto>(raw) }.getOrNull()
        }
        val approvedCrTaskIds = database.projectDao().observeChangeRequests(project.id).first()
            .filter { it.status == ApprovalStatus.APPROVED }
            .flatMap { cr ->
                runCatching { json.decodeFromString<ChangeRequestImpactDto>(cr.impactJson).addedTasks }
                    .getOrDefault(emptyList())
                    .map { it.id }
            }
            .toSet()

        if (plan != null && plan.tasks.isNotEmpty()) {
            val plannedIds = plan.tasks.map { it.id }.toSet()
            if (task.id !in plannedIds && task.id !in approvedCrTaskIds) {
                val reason = "Scope Guard blocked task '${task.title}' (${task.id}): not part of the locked plan or an approved Change Request."
                recordScopeGuardBlock(project.id, reason)
                return reason
            }
        }

        val scopeGuard = organizationRepository.getEmployee("emp_scope_guard")
        if (scopeGuard?.status == EmployeeStatus.ACTIVE && task.id !in approvedCrTaskIds) {
            val brief = project.briefJson?.let { raw ->
                runCatching { json.decodeFromString<ProjectBrief>(raw) }.getOrNull()
            }
            val taskText = "${task.title} ${task.description}".lowercase()
            val violatedClause = brief?.scopeOut
                ?.map { clause -> clause.trim() }
                ?.firstOrNull { clause -> clause.length >= 4 && taskText.contains(clause.lowercase()) }
            if (violatedClause != null) {
                val reason = "Scope Guard (${scopeGuard.name}) blocked task '${task.title}': matches out-of-scope brief constraint '$violatedClause'."
                recordScopeGuardBlock(project.id, reason)
                return reason
            }
        }
        return null
    }

    private suspend fun recordScopeGuardBlock(projectId: String, reason: String) {
        val now = System.currentTimeMillis()
        database.storageDao().insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "emp_scope_guard",
                action = "SCOPE_GUARD_BLOCKED",
                detail = reason,
                createdAt = now
            )
        )
        database.collaborationDao().insertMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                scope = MessageScope.OPS,
                scopeId = projectId,
                authorId = "emp_scope_guard",
                content = reason,
                createdAt = now
            )
        )
    }

    private suspend fun isExecutionPaused(projectId: String): Boolean {
        val companyPaused = database.storageDao().getSetting(KEY_COMPANY_PAUSED) == "true"
        if (companyPaused) return true
        val projPausedFlag = database.storageDao().getSetting("$KEY_PROJECT_PAUSED_PREFIX$projectId") == "true"
        if (projPausedFlag) return true
        val latestProj = database.projectDao().getProject(projectId)
        return latestProj?.status == ProjectStatus.PAUSED || latestProj?.status == ProjectStatus.STOPPED
    }

    private suspend fun compactHistoryInPlace(
        history: MutableList<ChatMessage>,
        employeeRoutes: ResolvedEmployeeRoutes
    ) {
        if (history.size <= 4) return
        val toCompact = history.subList(0, history.size - 2).toList()
        val tail = history.takeLast(2)

        val transcript = toCompact.joinToString("\n") { msg ->
            val body = msg.parts.joinToString(" ") { p ->
                when (p) {
                    is Part.Text -> p.text
                    is Part.ToolCall -> "[ToolCall ${p.name}: ${p.argumentsJson}]"
                    is Part.ToolResult -> "[ToolResult ${p.name}: ${p.content.take(300)}]"
                    is Part.File -> "[File ${p.name}]"
                    is Part.Image -> "[Image]"
                }
            }
            "${msg.role}: ${body.take(400)}"
        }

        val summary = summarizeWithUtilityModel(transcript, employeeRoutes)
            ?: "Compacted prior steps (${toCompact.size} messages):\n${transcript.take(1200)}"

        history.clear()
        history.add(ChatMessage(MessageRole.USER, listOf(Part.Text(summary))))
        history.addAll(tail)
    }

    private suspend fun summarizeWithUtilityModel(
        transcript: String,
        fallbackRoutes: ResolvedEmployeeRoutes
    ): String? {
        val utility = providerRepository.observeUtilityModel().first()
        val uProv = utility.providerId?.trim().orEmpty()
        val uModel = utility.modelId?.trim().orEmpty()
        val routes = if (uProv.isNotEmpty() && uModel.isNotEmpty()) {
            ResolvedEmployeeRoutes(
                primary = ModelRoute(uProv, uModel),
                fallback = fallbackRoutes.primary,
                temperature = 0.1
            )
        } else {
            fallbackRoutes
        }

        val sb = StringBuilder()
        runCatching {
            fallbackExecutor.execute(
                routes = routes,
                requestFactory = { route ->
                    LlmRequest(
                        model = route.modelId,
                        messages = listOf(
                            ChatMessage(
                                MessageRole.SYSTEM,
                                listOf(Part.Text("Summarize the execution transcript concisely, preserving exact numbers, facts, file paths, decisions, and open questions."))
                            ),
                            ChatMessage(MessageRole.USER, listOf(Part.Text(transcript.take(4000))))
                        ),
                        temperature = 0.1
                    )
                }
            ).collect { ev ->
                if (ev is StreamEvent.TextDelta) sb.append(ev.text)
            }
        }
        return sb.toString().trim().takeIf { it.isNotEmpty() }
    }

    private fun parseStructuredToolFallback(raw: String, step: Int): List<Part.ToolCall> {
        val candidate = extractJsonObject(raw) ?: return emptyList()
        val parsed = runCatching { json.decodeFromString<StructuredFallbackAction>(candidate) }.getOrNull()
            ?: return emptyList()
        if (!parsed.action.equals("tool_call", ignoreCase = true) || parsed.tool.isBlank()) {
            return emptyList()
        }
        return listOf(
            Part.ToolCall(
                id = "fallback_call_$step",
                name = parsed.tool.trim(),
                argumentsJson = parsed.arguments?.toString() ?: "{}"
            )
        )
    }

    private fun extractStructuredFinalAnswer(raw: String, usedFallback: Boolean): String {
        if (!usedFallback) return raw
        val candidate = extractJsonObject(raw) ?: return raw
        val parsed = runCatching { json.decodeFromString<StructuredFallbackAction>(candidate) }.getOrNull()
        return if (parsed != null && parsed.action.equals("final", ignoreCase = true) && parsed.answer.isNotBlank()) {
            parsed.answer
        } else {
            raw
        }
    }

    private fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        return if (start >= 0 && end > start) raw.substring(start, end + 1) else null
    }

    private fun buildBriefAndPlanSummary(project: ProjectEntity): String {
        val brief = project.briefJson?.let { runCatching { json.decodeFromString<ProjectBrief>(it) }.getOrNull() }
        val plan = project.planJson?.let { runCatching { json.decodeFromString<ProjectPlanDto>(it) }.getOrNull() }
        return buildString {
            appendLine("Project: ${project.title} (Language: ${project.language})")
            if (brief != null) {
                appendLine("Objective: ${brief.objective}")
                if (brief.deliverables.isNotEmpty()) {
                    appendLine("Deliverables: ${brief.deliverables.joinToString(", ")}")
                }
            }
            if (plan != null) {
                appendLine("Plan Summary: ${plan.summary}")
            }
        }.trim()
    }

    private suspend fun loadDependencyOutputs(
        projectId: String,
        taskId: String
    ): List<DependencyOutputSummary> {
        val deps = database.projectDao().getDependenciesForTask(taskId)
        if (deps.isEmpty()) return emptyList()
        val filesByTask = database.storageDao().observeFileRecords(projectId).first()
            .groupBy { it.taskId }

        return deps.mapNotNull { dep ->
            val predTask = database.projectDao().getTask(dep.dependsOnTaskId) ?: return@mapNotNull null
            val predFiles = filesByTask[predTask.id].orEmpty()
            val resultSummary = predTask.resultJson?.let { raw ->
                runCatching { json.decodeFromString<TaskResultPayload>(raw).summary }.getOrNull()
            } ?: "Completed upstream task '${predTask.title}'"
            if (predFiles.isNotEmpty()) {
                val latestFile = predFiles.maxByOrNull { it.version }!!
                DependencyOutputSummary(
                    fileName = latestFile.path,
                    version = latestFile.version,
                    summary = resultSummary
                )
            } else {
                DependencyOutputSummary(
                    fileName = "${predTask.id}_result.json",
                    version = 1,
                    summary = resultSummary
                )
            }
        }
    }

    internal fun extractThoughtBlock(raw: String): Pair<String?, String> {
        if (raw.isBlank()) return null to ""
        val thoughtTagRegex = Regex("(?s)<(thought|thinking|think)>(.*?)</\\1>", RegexOption.IGNORE_CASE)
        val matches = thoughtTagRegex.findAll(raw).toList()
        if (matches.isNotEmpty()) {
            val combinedThought = matches.mapNotNull { it.groupValues[2].trim().takeIf(String::isNotBlank) }.joinToString("\n\n")
            val cleaned = thoughtTagRegex.replace(raw, "").trim()
            return (combinedThought.takeIf { it.isNotBlank() }) to cleaned
        }
        val openTagRegex = Regex("<(thought|thinking|think)>", RegexOption.IGNORE_CASE)
        val openMatch = openTagRegex.find(raw)
        if (openMatch != null) {
            val thought = raw.substring(openMatch.range.last + 1)
                .replace(Regex("</(thought|thinking|think)>", RegexOption.IGNORE_CASE), "")
                .trim()
            val cleaned = raw.substring(0, openMatch.range.first).trim()
            return (thought.takeIf { it.isNotBlank() }) to cleaned
        }
        return null to raw
    }
}
