package com.example.domain.engine

import com.example.data.providers.ModelPricingCatalog
import com.example.data.room.AppDatabase
import com.example.data.room.entity.AgentTodoEntity
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.RunCheckpointEntity
import com.example.domain.models.ChatMessage
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.ModelRoute
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.StreamEvent
import com.example.domain.models.ToolSpec
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProviderRepository
import com.example.domain.usecases.EmployeeModelResolver
import com.example.domain.usecases.FallbackLlmExecutor
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.UUID
import kotlin.coroutines.coroutineContext

enum class RunMode {
    SOLO,
    DM,
    PROJECT_TASK
}

data class RunSpec(
    val runId: String = UUID.randomUUID().toString(),
    val employee: EmployeeEntity,
    val goal: String,
    val mode: RunMode = RunMode.SOLO,
    val projectId: String? = null,
    val taskId: String? = null,
    val acceptanceCriteria: String = "",
    val replyLanguageHint: String? = null,
    val initialHistory: List<ChatMessage> = emptyList(),
    val resumeCheckpointId: String? = null,
    val maxStepsOverride: Int? = null,
    val approvedCallSignatures: Set<String> = emptySet(),
    val requireFileEvidence: Boolean = false
)

sealed interface AgentEvent {
    data class Thought(val step: Int, val text: String) : AgentEvent
    data class ToolStarted(val step: Int, val callId: String, val tool: String, val argumentsJson: String) : AgentEvent
    data class ToolFinished(
        val step: Int,
        val callId: String,
        val tool: String,
        val success: Boolean,
        val durationMs: Long,
        val outputPreview: String,
        val offloadedPath: String? = null
    ) : AgentEvent
    data class TextDelta(val text: String) : AgentEvent
    data class TodoUpdated(val items: List<AgentTodoEntity>) : AgentEvent
    data class ContextStats(val estimatedTokens: Int, val contextWindow: Int, val totalCostUsd: Double) : AgentEvent
    data class Checkpoint(val checkpointId: String, val step: Int, val reason: String) : AgentEvent
    data class NeedsApproval(
        val runId: String,
        val checkpointId: String,
        val callSignature: String,
        val tool: String,
        val argumentsJson: String,
        val ruleKey: String,
        val reason: String,
        val preview: String
    ) : AgentEvent
    data class Completed(
        val runId: String,
        val summary: String,
        val finalAnswer: String,
        val modelUsed: String,
        val usedFallback: Boolean,
        val stepsTaken: Int,
        val totalInTokens: Int,
        val totalOutTokens: Int,
        val totalCostUsd: Double,
        val traceEntries: List<ToolCallTraceEntry>,
        val evidence: CompletionEvidence? = null
    ) : AgentEvent
    data class Paused(
        val runId: String,
        val checkpointId: String,
        val reason: String,
        val canResume: Boolean = true,
        val forBudget: Boolean = false,
        val missingItems: List<String> = emptyList()
    ) : AgentEvent
    data class Failed(val runId: String, val reason: String) : AgentEvent
}

@Serializable
private data class SerializableMessage(
    val role: String,
    val text: String
)

/**
 * Single unified real autonomous agent runtime used by DM, Solo, Playground (agent mode), and DAG tasks.
 */
class AgentRuntime(
    private val database: AppDatabase,
    private val organizationRepository: OrganizationRepository,
    private val providerRepository: ProviderRepository,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor,
    private val toolExecutor: AgentToolExecutor,
    private val hookEngine: HookEngine,
    private val rulesManager: RulesManager,
    private val operationRecorder: OperationEventRecorder? = null,
    private val skillManager: SkillManager? = null,
    private val hermesMemoryEngine: HermesMemoryEngine? = null
) {
    companion object {
        const val KEY_AUTONOMOUS_AGENT_PROMPT = "autonomous_agent_system_prompt"
        const val KEY_SAFETY_MODE = "safety_policy_mode"
        const val DEFAULT_MAX_STEPS = 40
        const val MAX_CONFIGURABLE_STEPS = 200
        const val MAX_LENGTH_CONTINUATIONS = 3
        const val MAX_PARALLEL_READS = 4

        val DEFAULT_AUTONOMOUS_PROMPT = """
            You are an autonomous specialist agent, not a passive chatbot.
            1. Plan before acting: for tasks with 2+ steps, create and maintain a checklist using `todo.manage`.
            2. Act with real tools: read files, run commands, search the web, create real deliverables. Never pretend a tool ran or fabricate outputs, URLs, or exit codes.
            3. Verify before finishing: read back or validate every file you created and confirm tests/commands actually ran.
            4. Finish explicitly: call `task.complete` with a concise summary and verified evidence (files, URLs, exitCodes) once all criteria are met.
            5. Never narrate intent alone (e.g. "I will now…") without making the tool call in the same turn.
            6. Respect pinned COMPANY_RULES.md / PROJECT_RULES.md at all times.
        """.trimIndent()

        val BUILTIN_CONTROL_TOOLS: List<ToolSpec> = listOf(
            ToolSpec(
                name = "task.complete",
                description = "Finish the current run with a verified summary and evidence (files created, URLs cited from tool output, command exit codes).",
                jsonSchema = """{"type":"object","properties":{"summary":{"type":"string"},"evidence":{"type":"object","properties":{"files":{"type":"array","items":{"type":"string"}},"urls":{"type":"array","items":{"type":"string"}},"exitCodes":{"type":"array","items":{"type":"string"}}}}},"required":["summary"]}"""
            ),
            ToolSpec(
                name = "todo.manage",
                description = "Persistently create, update, list, or clear your task checklist (items: [{id, text, status: pending|in_progress|done|cancelled, note?}]).",
                jsonSchema = """{"type":"object","properties":{"action":{"type":"string","enum":["set","upsert","list","clear"]},"items":{"type":"array","items":{"type":"object","properties":{"id":{"type":"string"},"text":{"type":"string"},"status":{"type":"string"},"note":{"type":"string"}},"required":["text"]}}},"required":["action"]}"""
            ),
            ToolSpec(
                name = "ask_user",
                description = "Pause execution cleanly to ask the Chairman a single blocking question with optional choices.",
                jsonSchema = """{"type":"object","properties":{"question":{"type":"string"},"options":{"type":"array","items":{"type":"string"}}},"required":["question"]}"""
            )
        )
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun run(spec: RunSpec): Flow<AgentEvent> = flow {
        val dao = database.agentV5Dao()
        val existingCheckpoint = spec.resumeCheckpointId?.let { dao.getCheckpoint(it) }
        val effectiveRunId = existingCheckpoint?.id ?: spec.runId
        val todoScopeKey = when (spec.mode) {
            RunMode.PROJECT_TASK -> "task:${spec.taskId ?: effectiveRunId}"
            RunMode.DM -> "dm:${spec.employee.id}"
            RunMode.SOLO -> "solo:$effectiveRunId"
        }

        val effectiveProjectId = spec.projectId ?: "solo_workspace"
        val roleTools = toolExecutor.getAllowedTools(spec.employee, effectiveProjectId)
        val mergedTools = (roleTools + BUILTIN_CONTROL_TOOLS).distinctBy { it.name }
        val allowedToolNames = mergedTools.map { it.name }.toSet()

        val initialRoutes = modelResolver.resolveForContext(
            employeeId = spec.employee.id,
            projectId = spec.projectId,
            taskId = spec.taskId,
            departmentId = spec.employee.departmentId,
            requireTools = mergedTools.isNotEmpty()
        )
        if (initialRoutes.primary == null && initialRoutes.fallback == null) {
            emit(AgentEvent.Failed(effectiveRunId, "No enabled LLM provider/model configured for ${spec.employee.name}."))
            return@flow
        }

        val maxSteps = (spec.maxStepsOverride
            ?: database.storageDao().getSetting(AgentTurnLoop.KEY_MAX_STEPS_PER_TASK)?.toIntOrNull()
            ?: DEFAULT_MAX_STEPS).coerceIn(1, MAX_CONFIGURABLE_STEPS)
        val safetyMode = database.storageDao().getSetting(KEY_SAFETY_MODE) ?: "AUTO"
        val perTaskCap = database.storageDao().getSetting(AgentTurnLoop.KEY_PER_TASK_CAP_USD)
            ?.toDoubleOrNull()?.coerceAtLeast(0.05) ?: AgentTurnLoop.DEFAULT_PER_TASK_CAP_USD
        val customAutoPrompt = database.storageDao().getSetting(KEY_AUTONOMOUS_AGENT_PROMPT)
            ?.trim()?.takeIf { it.isNotEmpty() } ?: DEFAULT_AUTONOMOUS_PROMPT
        val pinnedRulesBlock = rulesManager.buildPinnedRulesBlock(spec.projectId)
        val handbook = organizationRepository.getCompanyHandbook()

        val history = mutableListOf<ChatMessage>()
        val traceEntries = mutableListOf<ToolCallTraceEntry>()
        var startStep = 1
        var totalIn = 0
        var totalOut = 0
        var totalCost = 0.0
        var lastModelUsed = (initialRoutes.primary ?: initialRoutes.fallback!!).modelId
        var usedAnyFallback = false
        var nudgeCount = 0
        var continuationCount = 0
        val toolSigCounts = mutableMapOf<String, Int>()
        val downgradedRoutes = mutableSetOf<ModelRoute>()
        val readSemaphore = Semaphore(MAX_PARALLEL_READS)

        if (existingCheckpoint != null) {
            val restoredMessages = runCatching {
                json.decodeFromString<List<SerializableMessage>>(existingCheckpoint.historyJson)
            }.getOrDefault(emptyList())
            restoredMessages.forEach { sm ->
                val role = runCatching { MessageRole.valueOf(sm.role) }.getOrDefault(MessageRole.USER)
                history.add(ChatMessage(role, listOf(Part.Text(sm.text))))
            }
            traceEntries.addAll(
                runCatching { json.decodeFromString<List<ToolCallTraceEntry>>(existingCheckpoint.traceJson) }
                    .getOrDefault(emptyList())
            )
            startStep = existingCheckpoint.stepReached + 1
            totalIn = existingCheckpoint.totalInTokens
            totalOut = existingCheckpoint.totalOutTokens
            totalCost = existingCheckpoint.totalCostUsd
            dao.updateCheckpointStatus(existingCheckpoint.id, "RESUMED", System.currentTimeMillis())
        } else {
            history.addAll(spec.initialHistory)
            history.add(
                ChatMessage(
                    MessageRole.USER,
                    listOf(
                        Part.Text(
                            buildString {
                                append(spec.goal.trim())
                                if (spec.acceptanceCriteria.isNotBlank()) {
                                    appendLine()
                                    append("Acceptance Criteria: ${spec.acceptanceCriteria}")
                                }
                            }
                        )
                    )
                )
            )
        }

        val currentTodos = runCatching { dao.getTodos(todoScopeKey) }.getOrDefault(emptyList())
        if (currentTodos.isNotEmpty()) emit(AgentEvent.TodoUpdated(currentTodos))

        val endStep = (startStep - 1) + maxSteps
        var activeCompletionEvidence: CompletionEvidence? = null
        var lastStepReached = startStep - 1

        for (step in startStep..endStep) {
            coroutineContext.ensureActive()
            lastStepReached = step

            val stepRoutes = modelResolver.resolveForContext(
                employeeId = spec.employee.id,
                projectId = spec.projectId,
                taskId = spec.taskId,
                departmentId = spec.employee.departmentId,
                requireTools = mergedTools.isNotEmpty()
            ).takeIf { it.primary != null || it.fallback != null } ?: initialRoutes
            val stepPrimary = stepRoutes.primary ?: stepRoutes.fallback!!
            val liveProviders = providerRepository.observeProviders().first()
            val modelMeta = liveProviders
                .firstOrNull { it.provider.id == stepPrimary.providerId }
                ?.models?.firstOrNull { it.entity.modelId == stepPrimary.modelId }
            val caps = modelMeta?.capabilities ?: ProviderCapabilities()
            val downgradeExpired = !caps.toolCalling &&
                caps.probeSummary?.startsWith("auto-downgraded") == true &&
                ToolCapabilityClassifier.isDowngradeExpired(caps.lastProbedAt)
            val effectiveToolCalling = (caps.toolCalling || downgradeExpired) && stepPrimary !in downgradedRoutes
            val useStructuredFallback = mergedTools.isNotEmpty() && !effectiveToolCalling

            val budgetCapsEnabled = database.storageDao().getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_BUDGET_CAPS_ENABLED) != "false"
            if (budgetCapsEnabled && totalCost >= perTaskCap) {
                val cpId = saveCheckpoint(
                    effectiveRunId, spec, history, traceEntries, step - 1,
                    totalIn, totalOut, totalCost, "Per-run budget cap ($perTaskCap USD) reached."
                )
                emit(AgentEvent.Checkpoint(cpId, step - 1, "Budget cap reached"))
                emit(AgentEvent.Paused(effectiveRunId, cpId, "Per-run budget cap ($perTaskCap USD) reached.", canResume = true, forBudget = true))
                return@flow
            }

            val todoBlock = hookEngine.formatTodoChecklist(todoScopeKey)
            val memories = organizationRepository.getRelevantMemories(spec.employee.id, spec.goal, limit = 5)
            val skills = skillManager?.selectRelevantSkills("${spec.goal} ${spec.employee.title}", limit = 2).orEmpty()
            val memSnap = hermesMemoryEngine?.getSnapshot()

            val fullTaskBlock = buildString {
                appendLine(customAutoPrompt)
                appendLine()
                appendLine(pinnedRulesBlock)
                if (todoBlock.isNotBlank()) {
                    appendLine()
                    appendLine(todoBlock)
                }
                if (spec.acceptanceCriteria.isNotBlank()) {
                    appendLine()
                    appendLine("Acceptance Criteria: ${spec.acceptanceCriteria}")
                }
            }.trim()

            val pinnedPreviewTokens = PromptAssembler.approxTokens(handbook) +
                PromptAssembler.approxTokens(spec.employee.rolePrompt) +
                PromptAssembler.approxTokens(fullTaskBlock)
            val compacted = ContextManager.compactIfNeeded(
                goal = spec.goal,
                acceptanceCriteria = spec.acceptanceCriteria,
                todoChecklist = todoBlock,
                pinnedTokens = pinnedPreviewTokens,
                history = history,
                contextWindow = caps.contextWindow,
                projectId = spec.projectId
            )
            if (compacted.compactedMessageCount > 0 || compacted.offloadedCount > 0) {
                history.clear()
                history.addAll(compacted.retainedHistory)
            }

            val assembled = PromptAssembler.assemble(
                PromptAssemblyRequest(
                    companyHandbook = handbook,
                    employee = spec.employee,
                    relevantMemories = memories,
                    currentTaskAndCriteria = fullTaskBlock,
                    allowedTools = mergedTools,
                    includeOutputTemplate = spec.mode == RunMode.PROJECT_TASK && !useStructuredFallback,
                    useStructuredToolFallback = useStructuredFallback,
                    replyLanguageHint = spec.replyLanguageHint,
                    contextWindowTokens = caps.contextWindow,
                    historyMessages = history,
                    budgets = PromptSectionBudgets.scaledForContextWindow(caps.contextWindow),
                    relevantSkills = skills,
                    hermesMemorySnapshot = memSnap
                )
            )

            emit(AgentEvent.ContextStats(assembled.estimatedTotalTokens, caps.contextWindow, totalCost))

            val requestMessages = listOf(
                ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(assembled.systemPrompt)))
            ) + assembled.retainedHistory

            val textBuffer = StringBuilder()
            val emittedCalls = mutableListOf<Part.ToolCall>()
            var stepIn = 0
            var stepOut = 0
            var stepCost = 0.0
            var stepError: String? = null
            var finishReason: String? = null
            var activeRoute = stepPrimary

            fallbackExecutor.execute(
                routes = stepRoutes,
                requestFactory = { route ->
                    LlmRequest(
                        model = route.modelId,
                        messages = requestMessages,
                        tools = if (useStructuredFallback) emptyList() else mergedTools,
                        temperature = stepRoutes.temperature
                    )
                },
                onRouteActivated = { route, fallbackUsed ->
                    activeRoute = route
                    lastModelUsed = route.modelId
                    if (fallbackUsed) usedAnyFallback = true
                }
            ).collect { ev ->
                when (ev) {
                    is StreamEvent.TextDelta -> {
                        textBuffer.append(ev.text)
                        emit(AgentEvent.TextDelta(ev.text))
                    }
                    is StreamEvent.ToolCall -> {
                        emittedCalls.add(Part.ToolCall(ev.id, ev.name, ev.argumentsJson))
                    }
                    is StreamEvent.Usage -> {
                        stepIn = ev.inTokens
                        stepOut = ev.outTokens
                        stepCost = ev.costUsd
                    }
                    is StreamEvent.Done -> finishReason = ev.finishReason
                    is StreamEvent.Error -> stepError = ev.message
                }
            }

            if (stepIn > 0 || stepOut > 0 || stepCost > 0.0) {
                val effectiveStepCost = if (stepCost > 0.0) {
                    stepCost
                } else {
                    val prov = liveProviders.firstOrNull { it.provider.id == activeRoute.providerId }?.provider
                    val mdl = liveProviders.firstOrNull { it.provider.id == activeRoute.providerId }
                        ?.models?.firstOrNull { it.entity.modelId == activeRoute.modelId }?.entity
                    val pricing = ModelPricingCatalog.resolveDefaults(
                        baseUrl = prov?.baseUrl.orEmpty(),
                        modelId = activeRoute.modelId,
                        requestedInPrice = mdl?.inputPricePer1M ?: 0.0,
                        requestedOutPrice = mdl?.outputPricePer1M ?: 0.0,
                        requestedCaps = caps
                    )
                    ModelPricingCatalog.estimateCostUsd(stepIn, stepOut, pricing.inputPricePer1M, pricing.outputPricePer1M)
                }
                totalIn += stepIn
                totalOut += stepOut
                totalCost += effectiveStepCost
                providerRepository.recordUsage(
                    employeeId = spec.employee.id,
                    projectId = spec.projectId,
                    providerId = activeRoute.providerId,
                    model = activeRoute.modelId,
                    inTokens = stepIn,
                    outTokens = stepOut,
                    costUsd = effectiveStepCost
                )
            }

            val rawText = textBuffer.toString().trim()
            if (stepError != null && rawText.isEmpty() && emittedCalls.isEmpty()) {
                if (!useStructuredFallback && ToolCapabilityClassifier.isExplicitNativeToolUnsupportedError(stepError!!)) {
                    downgradeRouteWithTimestamp(activeRoute, stepError!!)
                    downgradedRoutes.add(activeRoute)
                    continue
                }
                emit(AgentEvent.Failed(effectiveRunId, "Provider failed on step $step: $stepError"))
                return@flow
            }

            // Length cutoff recovery (P14)
            if (emittedCalls.isEmpty() && ToolCapabilityClassifier.isLengthStopReason(finishReason) && continuationCount < MAX_LENGTH_CONTINUATIONS) {
                continuationCount++
                history.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text(rawText))))
                history.add(
                    ChatMessage(
                        MessageRole.USER,
                        listOf(Part.Text("Your previous output was cut off due to length limit. Continue cleanly from where you stopped (or write the rest using file.write with append=true)."))
                    )
                )
                continue
            }

            // Parse structured fallback tool call if native list is empty
            val parsedStructured = if (emittedCalls.isEmpty()) {
                StructuredToolCallParser.parseAndValidate(rawText, step, mergedTools)
            } else StructuredParseOutcome.NotStructured

            val resolvedCalls = when {
                emittedCalls.isNotEmpty() -> emittedCalls
                parsedStructured is StructuredParseOutcome.ToolCalls -> parsedStructured.calls
                else -> emptyList()
            }

            if (rawText.isNotBlank() && resolvedCalls.isNotEmpty()) {
                emit(AgentEvent.Thought(step, rawText.take(600)))
            }

            if (resolvedCalls.isNotEmpty()) {
                // Separate parallelizable read-only calls vs sequential mutating/control calls
                val readOnlyCalls = resolvedCalls.filter { ToolCapabilityClassifier.isReadOnly(it.name) }
                val sequentialCalls = resolvedCalls.filterNot { ToolCapabilityClassifier.isReadOnly(it.name) }
                val resultsByCallId = mutableMapOf<String, Part>()
                val useTextResults = useStructuredFallback || emittedCalls.isEmpty()

                history.add(
                    ChatMessage(
                        MessageRole.ASSISTANT,
                        buildList {
                            if (rawText.isNotEmpty()) add(Part.Text(rawText))
                            if (emittedCalls.isNotEmpty()) addAll(resolvedCalls)
                        }
                    )
                )

                // PreToolUse checks first for every call
                val approvedCallsToRun = mutableListOf<Part.ToolCall>()
                for (call in resolvedCalls) {
                    val remaining = if (budgetCapsEnabled) (perTaskCap - totalCost).coerceAtLeast(0.0) else null
                    val verdict = hookEngine.preToolUse(
                        runId = effectiveRunId,
                        projectId = spec.projectId,
                        taskId = spec.taskId,
                        employee = spec.employee,
                        call = call,
                        allowedToolNames = allowedToolNames,
                        budgetRemainingUsd = remaining,
                        safetyMode = safetyMode,
                        approvedCallSignatures = spec.approvedCallSignatures
                    )
                    when (verdict) {
                        is PreToolVerdict.Allow -> approvedCallsToRun.add(call)
                        is PreToolVerdict.Deny -> {
                            val deniedMsg = "BLOCKED by HookEngine (${verdict.ruleKey}): ${verdict.reason}"
                            emit(AgentEvent.ToolFinished(step, call.id, call.name, false, 0L, deniedMsg))
                            resultsByCallId[call.id] = wrapResultPart(call, deniedMsg, false, useTextResults, "hook_engine")
                            if (hookEngine.getViolationCount(effectiveRunId) >= HookEngine.MAX_VIOLATIONS_BEFORE_PAUSE) {
                                val cpId = saveCheckpoint(
                                    effectiveRunId, spec, history, traceEntries, step,
                                    totalIn, totalOut, totalCost, "Paused after 3 rule violations."
                                )
                                emit(AgentEvent.Paused(effectiveRunId, cpId, "Paused after 3 rule violations: ${verdict.reason}", canResume = true))
                                return@flow
                            }
                        }
                        is PreToolVerdict.NeedsApproval -> {
                            val cpId = saveCheckpoint(
                                effectiveRunId, spec, history, traceEntries, step - 1,
                                totalIn, totalOut, totalCost, verdict.reason
                            )
                            emit(
                                AgentEvent.NeedsApproval(
                                    runId = effectiveRunId,
                                    checkpointId = cpId,
                                    callSignature = "${call.name.trim()}:${call.argumentsJson.trim()}",
                                    tool = call.name,
                                    argumentsJson = call.argumentsJson,
                                    ruleKey = verdict.ruleKey,
                                    reason = verdict.reason,
                                    preview = verdict.commandPreview
                                )
                            )
                            emit(AgentEvent.Paused(effectiveRunId, cpId, verdict.reason, canResume = true))
                            return@flow
                        }
                    }
                }

                // Execute parallel read-only calls
                val parallelTargets = approvedCallsToRun.filter { it in readOnlyCalls }
                if (parallelTargets.isNotEmpty()) {
                    parallelTargets.forEach { emit(AgentEvent.ToolStarted(step, it.id, it.name, it.argumentsJson)) }
                    val outcomes = coroutineScope {
                        parallelTargets.map { call ->
                            async {
                                readSemaphore.withPermit {
                                    val t0 = System.currentTimeMillis()
                                    val out = toolExecutor.executeTool(effectiveProjectId, spec.taskId ?: effectiveRunId, spec.employee, call)
                                    val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                                    Triple(call, out, dt)
                                }
                            }
                        }.awaitAll()
                    }
                    for ((call, outcome, dt) in outcomes) {
                        val sig = "${call.name.trim()}:${call.argumentsJson.trim()}"
                        val rep = (toolSigCounts[sig] ?: 0) + 1
                        toolSigCounts[sig] = rep
                        val post = hookEngine.postToolUse(
                            effectiveRunId, spec.projectId, spec.taskId, spec.employee.id,
                            call.name, outcome.content, outcome.success, rep
                        )
                        val body = if (post.loopWarning != null) "${post.sanitizedContent}\n\n[${post.loopWarning}]" else post.sanitizedContent
                        traceEntries.add(
                            ToolCallTraceEntry(step, call.name, outcome.source, call.argumentsJson, dt, outcome.success, body.take(400), rawText.take(240).takeIf { it.isNotBlank() })
                        )
                        emit(AgentEvent.ToolFinished(step, call.id, call.name, outcome.success, dt, body.take(300), post.offloadedPath))
                        resultsByCallId[call.id] = wrapResultPart(call, body, outcome.success, useTextResults, outcome.source)
                    }
                }

                // Execute sequential mutating/control calls
                val seqTargets = approvedCallsToRun.filter { it in sequentialCalls }
                var completeRequested: CompletionEvidence? = null
                for (call in seqTargets) {
                    emit(AgentEvent.ToolStarted(step, call.id, call.name, call.argumentsJson))
                    val t0 = System.currentTimeMillis()
                    when (call.name.trim()) {
                        "todo.manage" -> {
                            val (outText, updated) = handleTodoManage(todoScopeKey, call.argumentsJson)
                            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                            emit(AgentEvent.TodoUpdated(updated))
                            traceEntries.add(ToolCallTraceEntry(step, "todo.manage", "room_agent_todos", call.argumentsJson, dt, true, outText.take(300)))
                            emit(AgentEvent.ToolFinished(step, call.id, "todo.manage", true, dt, outText.take(300)))
                            resultsByCallId[call.id] = wrapResultPart(call, outText, true, useTextResults, "room_agent_todos")
                        }
                        "ask_user" -> {
                            val argsObj = runCatching { json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
                            val question = (argsObj?.get("question") as? JsonPrimitive)?.content ?: "Clarification needed from Chairman."
                            val cpId = saveCheckpoint(effectiveRunId, spec, history, traceEntries, step, totalIn, totalOut, totalCost, question)
                            emit(AgentEvent.Checkpoint(cpId, step, question))
                            emit(AgentEvent.Paused(effectiveRunId, cpId, question, canResume = true))
                            return@flow
                        }
                        "task.complete" -> {
                            val parsed = parseCompletionEvidence(call.argumentsJson)
                            completeRequested = parsed
                            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                            traceEntries.add(ToolCallTraceEntry(step, "task.complete", "agent_runtime", call.argumentsJson, dt, true, parsed.summary.take(300)))
                            emit(AgentEvent.ToolFinished(step, call.id, "task.complete", true, dt, parsed.summary.take(300)))
                            resultsByCallId[call.id] = wrapResultPart(call, "Completion requested. Running Stop gate verification...", true, useTextResults, "agent_runtime")
                        }
                        else -> {
                            val out = toolExecutor.executeTool(effectiveProjectId, spec.taskId ?: effectiveRunId, spec.employee, call)
                            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                            val sig = "${call.name.trim()}:${call.argumentsJson.trim()}"
                            val rep = (toolSigCounts[sig] ?: 0) + 1
                            toolSigCounts[sig] = rep
                            val post = hookEngine.postToolUse(
                                effectiveRunId, spec.projectId, spec.taskId, spec.employee.id,
                                call.name, out.content, out.success, rep
                            )
                            val body = if (post.loopWarning != null) "${post.sanitizedContent}\n\n[${post.loopWarning}]" else post.sanitizedContent
                            traceEntries.add(
                                ToolCallTraceEntry(step, call.name, out.source, call.argumentsJson, dt, out.success, body.take(400), rawText.take(240).takeIf { it.isNotBlank() })
                            )
                            emit(AgentEvent.ToolFinished(step, call.id, call.name, out.success, dt, body.take(300), post.offloadedPath))
                            resultsByCallId[call.id] = wrapResultPart(call, body, out.success, useTextResults, out.source)
                        }
                    }
                }

                // Append tool results strictly in original order
                val orderedResultParts = resolvedCalls.mapNotNull { resultsByCallId[it.id] }
                if (orderedResultParts.isNotEmpty()) {
                    history.add(ChatMessage(if (useTextResults) MessageRole.USER else MessageRole.TOOL, orderedResultParts))
                }

                if (completeRequested != null) {
                    activeCompletionEvidence = completeRequested
                    val verdict = hookEngine.evaluateStopGate(
                        runId = effectiveRunId,
                        projectId = spec.projectId,
                        taskId = spec.taskId,
                        employeeId = spec.employee.id,
                        todoScopeKey = todoScopeKey,
                        finalText = completeRequested.summary,
                        completionEvidence = completeRequested,
                        traceEntries = traceEntries,
                        userLanguageHint = spec.replyLanguageHint,
                        toolsAvailable = mergedTools.isNotEmpty(),
                        priorNudgeCount = nudgeCount,
                        requireFileEvidenceIfFileTask = spec.requireFileEvidence
                    )
                    when (verdict) {
                        is StopVerdict.Allow -> {
                            existingCheckpoint?.let { dao.updateCheckpointStatus(it.id, "COMPLETED", System.currentTimeMillis()) }
                            emit(
                                AgentEvent.Completed(
                                    runId = effectiveRunId,
                                    summary = completeRequested.summary,
                                    finalAnswer = completeRequested.summary,
                                    modelUsed = lastModelUsed,
                                    usedFallback = usedAnyFallback,
                                    stepsTaken = step,
                                    totalInTokens = totalIn,
                                    totalOutTokens = totalOut,
                                    totalCostUsd = totalCost,
                                    traceEntries = traceEntries,
                                    evidence = completeRequested
                                )
                            )
                            return@flow
                        }
                        is StopVerdict.Nudge -> {
                            nudgeCount++
                            history.add(
                                ChatMessage(
                                    MessageRole.USER,
                                    listOf(Part.Text("COMPLETION GATE FAILED: ${verdict.reason}. Fix every missing item using tools, then call `task.complete` again."))
                                )
                            )
                            continue
                        }
                        is StopVerdict.PauseForViolations -> {
                            val cpId = saveCheckpoint(effectiveRunId, spec, history, traceEntries, step, totalIn, totalOut, totalCost, verdict.reason)
                            emit(AgentEvent.Paused(effectiveRunId, cpId, verdict.reason, canResume = true, missingItems = verdict.missingItems))
                            return@flow
                        }
                    }
                }
                continue
            }

            // Plain text final answer -> enforce Stop gate (honesty + intent-only check)
            val answerText = when (parsedStructured) {
                is StructuredParseOutcome.FinalAnswer -> parsedStructured.answer
                else -> rawText
            }
            val verdict = hookEngine.evaluateStopGate(
                runId = effectiveRunId,
                projectId = spec.projectId,
                taskId = spec.taskId,
                employeeId = spec.employee.id,
                todoScopeKey = todoScopeKey,
                finalText = answerText,
                completionEvidence = activeCompletionEvidence,
                traceEntries = traceEntries,
                userLanguageHint = spec.replyLanguageHint,
                toolsAvailable = mergedTools.isNotEmpty(),
                priorNudgeCount = nudgeCount,
                requireFileEvidenceIfFileTask = spec.requireFileEvidence
            )
            when (verdict) {
                is StopVerdict.Allow -> {
                    existingCheckpoint?.let { dao.updateCheckpointStatus(it.id, "COMPLETED", System.currentTimeMillis()) }
                    emit(
                        AgentEvent.Completed(
                            runId = effectiveRunId,
                            summary = answerText.lineSequence().firstOrNull { it.isNotBlank() }?.take(200) ?: answerText.take(200),
                            finalAnswer = answerText,
                            modelUsed = lastModelUsed,
                            usedFallback = usedAnyFallback,
                            stepsTaken = step,
                            totalInTokens = totalIn,
                            totalOutTokens = totalOut,
                            totalCostUsd = totalCost,
                            traceEntries = traceEntries,
                            evidence = activeCompletionEvidence
                        )
                    )
                    return@flow
                }
                is StopVerdict.Nudge -> {
                    nudgeCount++
                    history.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text(answerText))))
                    history.add(
                        ChatMessage(
                            MessageRole.USER,
                            listOf(Part.Text("COMPLETION GATE: ${verdict.reason}. Execute the required tool call(s) now instead of only describing them, then reply or call `task.complete`."))
                        )
                    )
                    continue
                }
                is StopVerdict.PauseForViolations -> {
                    val cpId = saveCheckpoint(effectiveRunId, spec, history, traceEntries, step, totalIn, totalOut, totalCost, verdict.reason)
                    emit(AgentEvent.Paused(effectiveRunId, cpId, verdict.reason, canResume = true, missingItems = verdict.missingItems))
                    return@flow
                }
            }
        }

        // Hit step limit -> save resumable checkpoint instead of failing
        val pauseReason = "Reached step limit ($maxSteps steps). Progress saved to checkpoint; tap Continue to resume."
        val cpId = saveCheckpoint(effectiveRunId, spec, history, traceEntries, lastStepReached, totalIn, totalOut, totalCost, pauseReason)
        emit(AgentEvent.Checkpoint(cpId, lastStepReached, pauseReason))
        emit(AgentEvent.Paused(effectiveRunId, cpId, pauseReason, canResume = true))
    }

    private suspend fun handleTodoManage(scopeKey: String, argsJson: String): Pair<String, List<AgentTodoEntity>> {
        val dao = database.agentV5Dao()
        val obj = runCatching { json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()
        val action = (obj?.get("action") as? JsonPrimitive)?.content?.lowercase() ?: "list"
        val now = System.currentTimeMillis()
        when (action) {
            "clear" -> {
                dao.clearTodos(scopeKey)
                return "Cleared todo checklist." to emptyList()
            }
            "set", "upsert" -> {
                if (action == "set") dao.clearTodos(scopeKey)
                val itemsArray = obj?.get("items") as? JsonArray ?: JsonArray(emptyList())
                val existing = dao.getTodos(scopeKey).associateBy { it.itemId }
                val entities = itemsArray.mapIndexedNotNull { idx, el ->
                    val item = el as? JsonObject ?: return@mapIndexedNotNull null
                    val text = (item["text"] as? JsonPrimitive)?.content?.trim().orEmpty()
                    if (text.isEmpty()) return@mapIndexedNotNull null
                    val itemId = (item["id"] as? JsonPrimitive)?.content?.trim()?.takeIf { it.isNotEmpty() } ?: "todo_${idx + 1}"
                    val status = (item["status"] as? JsonPrimitive)?.content?.trim()?.lowercase()
                        ?.takeIf { it in setOf("pending", "in_progress", "done", "cancelled") }
                        ?: existing[itemId]?.status ?: "pending"
                    val note = (item["note"] as? JsonPrimitive)?.content
                    AgentTodoEntity(
                        id = "$scopeKey:$itemId",
                        scopeKey = scopeKey,
                        itemId = itemId,
                        text = text,
                        status = status,
                        note = note,
                        sortOrder = idx,
                        updatedAt = now
                    )
                }
                if (entities.isNotEmpty()) dao.upsertTodos(entities)
            }
        }
        val latest = dao.getTodos(scopeKey)
        val summary = if (latest.isEmpty()) "No todo items." else latest.joinToString("\n") {
            "- [${it.status}] (${it.itemId}) ${it.text}"
        }
        return summary to latest
    }

    private fun parseCompletionEvidence(argsJson: String): CompletionEvidence {
        val obj = runCatching { json.parseToJsonElement(argsJson) as? JsonObject }.getOrNull()
        val summary = (obj?.get("summary") as? JsonPrimitive)?.content?.trim().orEmpty().ifEmpty { "Task completed." }
        val evObj = obj?.get("evidence") as? JsonObject
        fun readStrings(key: String): List<String> =
            (evObj?.get(key) as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }.orEmpty()
        return CompletionEvidence(
            summary = summary,
            files = readStrings("files"),
            urls = readStrings("urls"),
            exitCodes = readStrings("exitCodes")
        )
    }

    private fun wrapResultPart(
        call: Part.ToolCall,
        content: String,
        success: Boolean,
        useText: Boolean,
        source: String
    ): Part {
        val wrapped = UntrustedEnvelope.wrap(call.name, source, content)
        return if (useText) {
            Part.Text(wrapped)
        } else {
            Part.ToolResult(toolCallId = call.id, name = call.name, content = wrapped, isError = !success)
        }
    }

    private suspend fun downgradeRouteWithTimestamp(route: ModelRoute, errorDetail: String) {
        val providers = providerRepository.observeProviders().first()
        val model = providers.firstOrNull { it.provider.id == route.providerId }
            ?.models?.firstOrNull { it.entity.modelId == route.modelId } ?: return
        if (!model.capabilities.toolCalling) return
        providerRepository.saveModel(
            providerId = route.providerId,
            modelId = route.modelId,
            capabilities = model.capabilities.copy(
                toolCalling = false,
                lastProbedAt = System.currentTimeMillis(),
                probeSummary = "auto-downgraded: expires in 24h"
            ),
            inputPricePer1M = model.entity.inputPricePer1M,
            outputPricePer1M = model.entity.outputPricePer1M
        )
        database.storageDao().insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "agent_runtime",
                action = "CAPABILITY_AUTO_UPDATED",
                detail = "Downgraded ${route.providerId}/${route.modelId} toolCalling=false (24h TTL): ${errorDetail.take(140)}",
                createdAt = System.currentTimeMillis()
            )
        )
    }

    private suspend fun saveCheckpoint(
        runId: String,
        spec: RunSpec,
        history: List<ChatMessage>,
        trace: List<ToolCallTraceEntry>,
        stepReached: Int,
        inTokens: Int,
        outTokens: Int,
        costUsd: Double,
        reason: String
    ): String {
        val now = System.currentTimeMillis()
        val serHistory = history.takeLast(30).map { msg ->
            SerializableMessage(
                role = msg.role.name,
                text = msg.parts.joinToString("\n") { p ->
                    when (p) {
                        is Part.Text -> p.text
                        is Part.ToolCall -> "[ToolCall ${p.name}(${p.argumentsJson})]"
                        is Part.ToolResult -> "[ToolResult ${p.name}: ${p.content.take(500)}]"
                        is Part.File -> "[File ${p.name}]"
                        is Part.Image -> "[Image]"
                    }
                }
            )
        }
        val cp = RunCheckpointEntity(
            id = runId,
            mode = spec.mode.name,
            employeeId = spec.employee.id,
            projectId = spec.projectId,
            taskId = spec.taskId,
            goal = spec.goal,
            acceptanceCriteria = spec.acceptanceCriteria,
            historyJson = json.encodeToString(serHistory),
            traceJson = json.encodeToString(trace),
            stateBlock = "",
            stepReached = stepReached,
            totalInTokens = inTokens,
            totalOutTokens = outTokens,
            totalCostUsd = costUsd,
            pauseReason = reason,
            status = "PAUSED",
            createdAt = now,
            updatedAt = now
        )
        database.agentV5Dao().upsertCheckpoint(cp)
        return cp.id
    }
}
