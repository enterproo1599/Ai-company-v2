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

data class PlanArtifact(
    val planId: String,
    val title: String,
    val steps: List<String>,
    val filesLikelyTouched: List<String> = emptyList(),
    val commandsToRun: List<String> = emptyList(),
    val estimatedSteps: Int = steps.size.coerceAtLeast(1),
    val estimatedCostUsd: Double = 0.05
)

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
    val requireFileEvidence: Boolean = false,
    val continueWithoutRuntime: Boolean = false,
    val engineOverride: String? = null,
    val hermesServerId: String? = null,
    val planMode: Boolean = false,
    val planApproved: Boolean = false,
    val approvedPlan: PlanArtifact? = null,
    val isBackgroundRun: Boolean = false,
    val maxHardSteps: Int = AgentRuntime.DEFAULT_HARD_MAX_STEPS,
    val toolsetHint: List<String> = emptyList(),
    val allowedToolNamesOverride: Set<String>? = null,
    val isSubAgent: Boolean = false,
    val subAgentType: String? = null,
    val clarificationDefaultSelected: String? = null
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
    data class ContextStats(
        val estimatedTokens: Int,
        val contextWindow: Int,
        val totalCostUsd: Double,
        val cacheHitPercent: Int = 0,
        val contextPercent: Int = if (contextWindow > 0) ((estimatedTokens.toDouble() / contextWindow) * 100.0).toInt().coerceIn(0, 100) else 0,
        val contextWindowUnknown: Boolean = false,
        val compactionsCount: Int = 0
    ) : AgentEvent
    data class Checkpoint(val checkpointId: String, val step: Int, val reason: String) : AgentEvent
    data class PlanProposed(
        val runId: String,
        val checkpointId: String,
        val plan: PlanArtifact
    ) : AgentEvent
    data class NeedsClarification(
        val runId: String,
        val checkpointId: String,
        val question: String,
        val options: List<String>,
        val defaultOption: String,
        val patienceSeconds: Int = 60
    ) : AgentEvent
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
        val missingItems: List<String> = emptyList(),
        val runtimeOffline: Boolean = false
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
    private val hermesMemoryEngine: HermesMemoryEngine? = null,
    private val traceRecorder: TraceRecorder? = null,
    private val reliabilityStore: com.example.domain.eval.ModelReliabilityStore? = null,
    private val executionBackend: ExecutionBackend? = null,
    private val workspaceRoot: java.io.File? = null,
    private val reflectionService: com.example.domain.learning.ReflectionService? = null,
    private val runtimeManager: RuntimeManager? = null,
    private val workspaceCheckpointManager: WorkspaceCheckpointManager? = null,
    private val workspaceManager: com.example.data.tools.WorkspaceManager? = null,
    private val notificationHelper: com.example.service.NotificationHelper? = null,
    private val runtimeClockMs: () -> Long = { System.currentTimeMillis() },
    private val steeringController: RunSteeringController? = null
) {
    companion object {
        const val KEY_AUTONOMOUS_AGENT_PROMPT = "autonomous_agent_system_prompt"
        const val KEY_SAFETY_MODE = "safety_policy_mode"
        const val DEFAULT_MAX_STEPS = 40
        const val DEFAULT_HARD_MAX_STEPS = 100
        const val STEP_EXTENSION_INCREMENT = 20
        const val RECENT_TODO_WINDOW_STEPS = 10
        const val KEY_CLARIFY_PATIENCE_SEC = "clarify_patience_seconds"
        const val DEFAULT_CLARIFY_PATIENCE_SEC = 60
        const val MAX_CONFIGURABLE_STEPS = 200
        const val MAX_LENGTH_CONTINUATIONS = 3
        const val MAX_PARALLEL_READS = 4

        val PLAN_MODE_CONTROL_TOOLS: Set<String> = setOf(
            "plan.propose", "todo.manage", "ask_user", "task.complete", "tool.search", "company.handbook.read"
        )

        val DEFAULT_AUTONOMOUS_PROMPT = """
            You are an autonomous specialist agent, not a passive chatbot.
            1. Plan before acting: for tasks with 2+ steps, create and maintain a checklist using `todo.manage`.
            2. Act with real tools: read files, run commands, search the web, create real deliverables. Never pretend a tool ran or fabricate outputs, URLs, or exit codes.
            3. Verify before finishing: read back or validate every file you created and confirm tests/commands actually ran.
            4. Finish explicitly: call `task.complete` with a concise summary and verified evidence (files, URLs, exitCodes) once all criteria are met.
            5. Never narrate intent alone (e.g. "I will now…") without making the tool call in the same turn.
            6. Respect pinned COMPANY_RULES.md / PROJECT_RULES.md at all times.
        """.trimIndent()

        val PLAN_PROPOSE_FALLBACK_SPEC: ToolSpec = ToolSpec(
            name = "plan.propose",
            description = "Propose a structured step-by-step plan (title, steps, files_likely_touched, commands_to_run) for Chairman approval before executing mutating work.",
            jsonSchema = """{"type":"object","properties":{"title":{"type":"string"},"steps":{"type":"array","items":{"type":"string"}},"files_likely_touched":{"type":"array","items":{"type":"string"}},"commands_to_run":{"type":"array","items":{"type":"string"}}},"required":["title","steps"]}"""
        )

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
                description = "Ask the Chairman at most one blocking clarifying question with 2-4 options and a default_option.",
                jsonSchema = """{"type":"object","properties":{"question":{"type":"string"},"options":{"type":"array","items":{"type":"string"}},"default_option":{"type":"string"}},"required":["question","options"]}"""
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
        val unapprovedPlanMode = spec.planMode && !spec.planApproved
        val baseMerged = (roleTools + BUILTIN_CONTROL_TOOLS + ToolsetResolver.TOOL_SEARCH_SPEC + ToolsetResolver.HANDBOOK_READ_SPEC + PLAN_PROPOSE_FALLBACK_SPEC)
            .distinctBy { it.name }
        val filteredMerged = baseMerged.let { list ->
            val subFiltered = if (spec.allowedToolNamesOverride != null) {
                list.filter { it.name in spec.allowedToolNamesOverride || it.name == "task.complete" }
            } else {
                list
            }
            if (unapprovedPlanMode) {
                subFiltered.filter { ToolCapabilityClassifier.isReadOnly(it.name) || it.name in PLAN_MODE_CONTROL_TOOLS }
            } else {
                subFiltered
            }
        }
        val mergedTools = filteredMerged
        val allowedToolNames = mergedTools.map { it.name }.toSet()
        val unlockedToolNames = mutableSetOf<String>()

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
        val pinnedRulesBlock = rulesManager.buildPinnedRulesBlock(spec.projectId)
        val handbook = organizationRepository.getCompanyHandbook()
        // Freeze memory snapshot, BM25 skill index & recall block at run start for prefix cache stability (Phase B1/D3/D4)
        val frozenMemories = organizationRepository.getRelevantMemories(spec.employee.id, spec.goal, limit = 5)
        val frozenSkills = skillManager?.selectRelevantSkills("${spec.goal} ${spec.employee.title}", limit = 10).orEmpty()
        val frozenSkillIndexLines = skillManager?.buildPromptSkillIndex("${spec.goal} ${spec.employee.title}").orEmpty()
        val frozenMemSnap = hermesMemoryEngine?.getSnapshot()
        val frozenRecallBlock = hermesMemoryEngine?.buildRecallBlockIfStrongMatch(spec.goal).orEmpty()

        val history = mutableListOf<ChatMessage>()
        val traceEntries = mutableListOf<ToolCallTraceEntry>()
        var startStep = 1
        var totalIn = 0
        var totalOut = 0
        var totalCacheRead = 0
        var totalCost = 0.0
        var lastModelUsed = (initialRoutes.primary ?: initialRoutes.fallback!!).modelId
        var usedAnyFallback = false
        var nudgeCount = 0
        var continuationCount = 0
        var stepsWithoutProgress = 0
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

        if (spec.planApproved && spec.approvedPlan != null) {
            val seededTodos = seedApprovedPlanTodos(todoScopeKey, spec.approvedPlan)
            if (seededTodos.isNotEmpty()) emit(AgentEvent.TodoUpdated(seededTodos))
            val stepsBullets = spec.approvedPlan.steps.mapIndexed { idx, s -> "${idx + 1}. $s" }.joinToString("\n")
            history.add(
                ChatMessage(
                    MessageRole.USER,
                    listOf(Part.Text("[APPROVED PLAN '${spec.approvedPlan.title}']:\n$stepsBullets\nExecute these steps and mark todos done."))
                )
            )
            emit(AgentEvent.Thought(startStep, "Plan approved — switching to execute mode on run $effectiveRunId."))
        }
        if (!spec.clarificationDefaultSelected.isNullOrBlank()) {
            history.add(
                ChatMessage(
                    MessageRole.USER,
                    listOf(Part.Text("[DEFAULT SELECTED: ${spec.clarificationDefaultSelected}] Continue immediately."))
                )
            )
        }

        val currentTodos = runCatching { dao.getTodos(todoScopeKey) }.getOrDefault(emptyList())
        if (currentTodos.isNotEmpty()) emit(AgentEvent.TodoUpdated(currentTodos))

        val initialEndStep = (startStep - 1) + maxSteps
        val hardEndStep = (startStep - 1) + spec.maxHardSteps.coerceIn(maxSteps, MAX_CONFIGURABLE_STEPS)

        val state = RunState(
            effectiveRunId = effectiveRunId,
            effectiveProjectId = effectiveProjectId,
            todoScopeKey = todoScopeKey,
            spec = spec,
            existingCheckpoint = existingCheckpoint,
            mergedTools = mergedTools,
            allowedToolNames = allowedToolNames,
            unlockedToolNames = unlockedToolNames,
            initialRoutes = initialRoutes,
            maxSteps = maxSteps,
            currentEndStep = initialEndStep,
            hardEndStep = hardEndStep,
            safetyMode = safetyMode,
            perTaskCap = perTaskCap,
            pinnedRulesBlock = pinnedRulesBlock,
            handbook = handbook,
            frozenMemories = frozenMemories,
            frozenSkills = frozenSkills,
            frozenSkillIndexLines = frozenSkillIndexLines,
            frozenMemSnap = frozenMemSnap,
            frozenRecallBlock = frozenRecallBlock,
            history = history,
            traceEntries = traceEntries,
            readSemaphore = readSemaphore,
            totalIn = totalIn,
            totalOut = totalOut,
            totalCacheRead = totalCacheRead,
            totalCost = totalCost,
            lastModelUsed = lastModelUsed,
            usedAnyFallback = usedAnyFallback,
            nudgeCount = nudgeCount,
            continuationCount = continuationCount,
            stepsWithoutProgress = stepsWithoutProgress,
            toolSigCounts = toolSigCounts,
            downgradedRoutes = downgradedRoutes
        )

        if (runtimeManager != null && !spec.continueWithoutRuntime && !spec.isSubAgent) {
            val ka = runtimeManager.checkOrRecoverKeepalive(effectiveProjectId)
            if (ka is KeepaliveResult.Offline) {
                val offReason = "Runtime offline (${ka.backendName}): ${ka.reason}. Fix runtime, Retry, or Continue without runtime."
                val cpId = saveCheckpoint(
                    effectiveRunId, spec, state.history, state.traceEntries, (startStep - 1).coerceAtLeast(0),
                    state.totalIn, state.totalOut, state.totalCost, offReason
                )
                notificationHelper?.notifyRuntimeOffline(effectiveRunId, ka.reason)
                emit(AgentEvent.Checkpoint(cpId, (startStep - 1).coerceAtLeast(0), offReason))
                emit(AgentEvent.Paused(effectiveRunId, cpId, offReason, canResume = true, runtimeOffline = true))
                return@flow
            }
            state.cachedRuntimeFacts = runtimeManager.probe(
                projectId = effectiveProjectId,
                safetyMode = safetyMode,
                maxSteps = maxSteps
            )
            state.lastKeepaliveCheckMs = runtimeClockMs()
        }

        steeringController?.registerStopCallback(effectiveRunId) {
            // Flag already set inside steeringController.requestStop(); cooperative loop handles checkpointing cleanly
        }
        try {
            var step = startStep
            while (step <= state.currentEndStep) {
                coroutineContext.ensureActive()
                state.lastStepReached = step
                if (!checkStopAndDrainSteers(step, state)) {
                    return@flow
                }
                if (!executeAgentStep(step, state)) {
                    return@flow
                }
                if (step == state.currentEndStep) {
                    val extended = tryAutoExtendStepBudget(step, state)
                    if (!extended) break
                }
                step++
            }
        } catch (ce: kotlinx.coroutines.CancellationException) {
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable) {
                saveCheckpoint(
                    effectiveRunId, spec, state.history, state.traceEntries, state.lastStepReached,
                    state.totalIn, state.totalOut, state.totalCost, "Cancelled safely."
                )
                traceRecorder?.appendStep(
                    effectiveRunId,
                    TraceStepEntry(t = System.currentTimeMillis(), step = state.lastStepReached, role = "hook", text = "cancelled_safely_checkpointed")
                )
            }
            throw ce
        } finally {
            steeringController?.clearRun(effectiveRunId)
        }

        // Hit step limit -> save resumable checkpoint instead of failing
        val pauseReason = "Reached step limit (${state.currentEndStep} steps). Progress saved to checkpoint; tap Continue to resume."
        val cpId = saveCheckpoint(
            effectiveRunId, spec, state.history, state.traceEntries, state.lastStepReached,
            state.totalIn, state.totalOut, state.totalCost, pauseReason
        )
        emit(AgentEvent.Checkpoint(cpId, state.lastStepReached, pauseReason))
        emit(AgentEvent.Paused(effectiveRunId, cpId, pauseReason, canResume = true))
    }

    private class RunState(
        val effectiveRunId: String,
        val effectiveProjectId: String,
        val todoScopeKey: String,
        val spec: RunSpec,
        val existingCheckpoint: RunCheckpointEntity?,
        val mergedTools: List<ToolSpec>,
        val allowedToolNames: Set<String>,
        val unlockedToolNames: MutableSet<String>,
        val initialRoutes: com.example.domain.models.ResolvedEmployeeRoutes,
        val maxSteps: Int,
        var currentEndStep: Int,
        val hardEndStep: Int,
        val safetyMode: String,
        val perTaskCap: Double,
        val pinnedRulesBlock: String,
        val handbook: String,
        val frozenMemories: List<com.example.data.room.entity.EmployeeMemoryEntity>,
        val frozenSkills: List<com.example.data.room.entity.SkillEntity>,
        val frozenSkillIndexLines: List<String>,
        val frozenMemSnap: HermesMemorySnapshot?,
        val frozenRecallBlock: String,
        val history: MutableList<ChatMessage>,
        val traceEntries: MutableList<ToolCallTraceEntry>,
        val readSemaphore: Semaphore,
        var totalIn: Int,
        var totalOut: Int,
        var totalCacheRead: Int,
        var totalCacheWrite: Int = 0,
        var totalCost: Double,
        var lastModelUsed: String,
        var usedAnyFallback: Boolean,
        var nudgeCount: Int,
        var continuationCount: Int,
        var stepsWithoutProgress: Int,
        val toolSigCounts: MutableMap<String, Int>,
        val downgradedRoutes: MutableSet<ModelRoute>,
        val skillsViewed: MutableSet<String> = mutableSetOf(),
        var compactionsCount: Int = 0,
        var totalCompactedMessages: Int = 0,
        var lastSummaryText: String = "",
        var activeCompletionEvidence: CompletionEvidence? = null,
        var lastStepReached: Int = 0,
        var lastKeepaliveCheckMs: Long = 0L,
        var cachedRuntimeFacts: RuntimeFacts? = null,
        val completedTodoIds: MutableSet<String> = mutableSetOf(),
        var riskyCheckpointDoneForStep: Int = -1,
        var lastTodoDoneStep: Int = -1,
        var clarificationsAsked: Int = 0
    )

    /** Returns true to continue to the next step, false if the run terminated (Completed/Paused/Failed). */
    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentEvent>.executeAgentStep(
        step: Int,
        state: RunState
    ): Boolean {
        val spec = state.spec
        val effectiveRunId = state.effectiveRunId
        val todoScopeKey = state.todoScopeKey

        val stepRoutes = modelResolver.resolveForContext(
            employeeId = spec.employee.id,
            projectId = spec.projectId,
            taskId = spec.taskId,
            departmentId = spec.employee.departmentId,
            requireTools = state.mergedTools.isNotEmpty()
        ).takeIf { it.primary != null || it.fallback != null } ?: state.initialRoutes
        val stepPrimary = stepRoutes.primary ?: stepRoutes.fallback!!
        val liveProviders = providerRepository.observeProviders().first()
        val modelMeta = liveProviders
            .firstOrNull { it.provider.id == stepPrimary.providerId }
            ?.models?.firstOrNull { it.entity.modelId == stepPrimary.modelId }
        val caps = modelMeta?.capabilities ?: ProviderCapabilities()
        val downgradeExpired = !caps.toolCalling &&
            caps.probeSummary?.startsWith("auto-downgraded") == true &&
            ToolCapabilityClassifier.isDowngradeExpired(caps.lastProbedAt)
        val prefersStructuredByReliability = reliabilityStore?.prefersStructuredMode(stepPrimary.providerId, stepPrimary.modelId) == true
        val effectiveToolCalling = (caps.toolCalling || downgradeExpired) && stepPrimary !in state.downgradedRoutes && !prefersStructuredByReliability
        val useStructuredFallback = state.mergedTools.isNotEmpty() && !effectiveToolCalling

        val budgetCapsEnabled = database.storageDao().getSetting(com.example.domain.models.CompanyLimitsConfig.KEY_BUDGET_CAPS_ENABLED) != "false"
        if (budgetCapsEnabled && state.totalCost >= state.perTaskCap) {
            val cpId = saveCheckpoint(
                effectiveRunId, spec, state.history, state.traceEntries, step - 1,
                state.totalIn, state.totalOut, state.totalCost, "Per-run budget cap (${state.perTaskCap} USD) reached."
            )
            emit(AgentEvent.Checkpoint(cpId, step - 1, "Budget cap reached"))
            emit(AgentEvent.Paused(effectiveRunId, cpId, "Per-run budget cap (${state.perTaskCap} USD) reached.", canResume = true, forBudget = true))
            return false
        }

        val nowMs = runtimeClockMs()
        if (runtimeManager != null && !spec.continueWithoutRuntime &&
            (nowMs - state.lastKeepaliveCheckMs) >= RuntimeManager.KEEPALIVE_INTERVAL_MS
        ) {
            state.lastKeepaliveCheckMs = nowMs
            val ka = runtimeManager.checkOrRecoverKeepalive(state.effectiveProjectId)
            if (ka is KeepaliveResult.Offline) {
                val offReason = "Runtime went offline (${ka.backendName}): ${ka.reason}. Paused cleanly — Fix, Retry, or Continue without runtime."
                val cpId = saveCheckpoint(
                    effectiveRunId, spec, state.history, state.traceEntries, step - 1,
                    state.totalIn, state.totalOut, state.totalCost, offReason
                )
                notificationHelper?.notifyRuntimeOffline(effectiveRunId, ka.reason)
                emit(AgentEvent.Checkpoint(cpId, step - 1, offReason))
                emit(AgentEvent.Paused(effectiveRunId, cpId, offReason, canResume = true, runtimeOffline = true))
                return false
            }
        }

        val todoBlock = hookEngine.formatTodoChecklist(todoScopeKey)
        val baseFacts = state.cachedRuntimeFacts ?: runtimeManager?.probe(
            projectId = state.effectiveProjectId,
            safetyMode = state.safetyMode,
            maxSteps = state.maxSteps,
            budgetRemainingUsd = if (budgetCapsEnabled) (state.perTaskCap - state.totalCost).coerceAtLeast(0.0) else null
        )?.also { state.cachedRuntimeFacts = it }
        val runtimeFacts = (baseFacts ?: RuntimeFacts(
            backendName = executionBackend?.backendName ?: "internal_sandbox"
        )).copy(
            workspacePath = spec.projectId ?: "solo_workspace",
            safetyMode = state.safetyMode,
            budgetRemainingUsd = if (budgetCapsEnabled) (state.perTaskCap - state.totalCost).coerceAtLeast(0.0) else null,
            maxSteps = state.maxSteps
        )
        val hintGroups = spec.toolsetHint
            .mapNotNull { h -> ToolGroup.entries.firstOrNull { it.id.equals(h.trim(), ignoreCase = true) } }
            .toSet()
        val resolvedToolset = ToolsetResolver.resolve(
            allAllowedTools = state.mergedTools,
            goal = spec.goal,
            unlockedToolNames = state.unlockedToolNames,
            extraGroups = hintGroups,
            runtimeFacts = if (runtimeManager != null) runtimeFacts else null
        )
        val activeTools = resolvedToolset.activeTools
        val kernelPrompt = PromptKernel.build(
            PromptKernelInput(
                employee = spec.employee,
                allowedToolsetGroups = resolvedToolset.activeGroups.map { it.id },
                companyHandbook = state.handbook,
                pinnedRules = state.pinnedRulesBlock,
                skills = state.frozenSkills,
                frozenMemories = state.frozenMemories,
                frozenHermesSnapshot = state.frozenMemSnap,
                runtimeFacts = runtimeFacts,
                goal = spec.goal,
                acceptanceCriteria = spec.acceptanceCriteria,
                todoChecklist = todoBlock,
                replyLanguageHint = spec.replyLanguageHint,
                activeTools = activeTools,
                useStructuredToolFallback = useStructuredFallback,
                contextWindowTokens = caps.contextWindow,
                includeOutputTemplate = spec.mode == RunMode.PROJECT_TASK && !useStructuredFallback,
                skillIndexLinesOverride = state.frozenSkillIndexLines.takeIf { it.isNotEmpty() },
                recallBlock = state.frozenRecallBlock
            )
        )

        val compacted = runContextCompactionV2(step, stepRoutes, kernelPrompt.fullSystemPrompt, todoBlock, caps.contextWindow, state)
        if (compacted.compactedMessageCount > 0 || compacted.offloadedCount > 0 || compacted.prunedToolResultsCount > 0) {
            state.history.clear()
            state.history.addAll(compacted.retainedHistory)
            if (compacted.compactedMessageCount > 0) {
                state.compactionsCount++
                state.totalCompactedMessages += compacted.compactedMessageCount
                state.lastSummaryText = compacted.stateBlock
            }
        }

        val histTokens = estimateHistoryTokens(state.history)
        val totalTok = kernelPrompt.estimatedTokens + histTokens
        val (safeWin, unknownWin) = ContextManager.resolveContextWindow(caps.contextWindow)
        val ctxPct = ((totalTok.toDouble() / safeWin) * 100.0).toInt().coerceIn(0, 100)
        val cachePct = if (state.totalIn > 0) ((state.totalCacheRead.toDouble() / state.totalIn) * 100.0).toInt().coerceIn(0, 100) else 0
        emit(AgentEvent.ContextStats(totalTok, safeWin, state.totalCost, cachePct, ctxPct, unknownWin, state.compactionsCount))

        val requestMessages = listOf(
            ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(kernelPrompt.fullSystemPrompt)))
        ) + state.history

        val stepStartMs = System.currentTimeMillis()
        val llmStep = executeLlmStep(
            stepRoutes = stepRoutes,
            stepPrimary = stepPrimary,
            requestMessages = requestMessages,
            tools = if (useStructuredFallback) emptyList() else activeTools,
            emitDelta = { delta -> emit(AgentEvent.TextDelta(delta)) }
        )
        val activeRoute = llmStep.activeRoute
        state.lastModelUsed = llmStep.lastModelUsed
        if (llmStep.usedFallback) state.usedAnyFallback = true

        if (llmStep.inTokens > 0 || llmStep.outTokens > 0 || llmStep.costUsd > 0.0) {
            val effectiveStepCost = resolveEffectiveStepCost(
                llmStep.costUsd, llmStep.inTokens, llmStep.outTokens, activeRoute, caps, liveProviders
            )
            state.totalIn += llmStep.inTokens
            state.totalOut += llmStep.outTokens
            state.totalCacheRead += llmStep.cacheReadTokens
            state.totalCacheWrite += llmStep.cacheWriteTokens
            state.totalCost += effectiveStepCost
            providerRepository.recordUsage(
                employeeId = spec.employee.id,
                projectId = spec.projectId,
                providerId = activeRoute.providerId,
                model = activeRoute.modelId,
                inTokens = llmStep.inTokens,
                outTokens = llmStep.outTokens,
                costUsd = effectiveStepCost
            )
        }

        val rawText = llmStep.rawText
        if (llmStep.error != null && rawText.isEmpty() && llmStep.emittedCalls.isEmpty()) {
            if (!useStructuredFallback && ToolCapabilityClassifier.isExplicitNativeToolUnsupportedError(llmStep.error)) {
                downgradeRouteWithTimestamp(activeRoute, llmStep.error)
                state.downgradedRoutes.add(activeRoute)
                return true
            }
            emit(AgentEvent.Failed(effectiveRunId, "Provider failed on step $step: ${llmStep.error}"))
            return false
        }

        // Length cutoff recovery (P14 + Phase C5): discard partial tool call when finish_reason == length
        if (ToolCapabilityClassifier.isLengthStopReason(llmStep.finishReason) && state.continuationCount < MAX_LENGTH_CONTINUATIONS) {
            state.continuationCount++
            if (llmStep.emittedCalls.isNotEmpty()) {
                state.history.add(
                    ChatMessage(
                        MessageRole.USER,
                        listOf(
                            Part.Text(
                                "Your previous tool call was cut off due to the output length limit and was discarded. " +
                                    "Write the file in smaller chunks using `file.write` with `append=true`."
                            )
                        )
                    )
                )
            } else {
                state.history.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text(rawText))))
                state.history.add(
                    ChatMessage(
                        MessageRole.USER,
                        listOf(Part.Text("Your previous output was cut off due to length limit. Continue cleanly from where you stopped (or write the rest using file.write with append=true)."))
                    )
                )
            }
            return true
        }

        // Normalize & repair native tool calls (Phase B4)
        var repairedAnyCall = false
        val normalizedNativeCalls = llmStep.emittedCalls.map { rawCall ->
            val targetSpec = state.mergedTools.firstOrNull { it.name == rawCall.name }
            val repaired = ToolCallRepair.repairArguments(rawCall.argumentsJson, targetSpec)
            if (repaired.wasRepaired) repairedAnyCall = true
            rawCall.copy(argumentsJson = repaired.argumentsJson)
        }

        val parsedStructured = if (normalizedNativeCalls.isEmpty()) {
            StructuredToolCallParser.parseAndValidate(rawText, step, activeTools)
        } else StructuredParseOutcome.NotStructured

        val resolvedCalls = when {
            normalizedNativeCalls.isNotEmpty() -> normalizedNativeCalls
            parsedStructured is StructuredParseOutcome.ToolCalls -> parsedStructured.calls
            else -> emptyList()
        }
        if (normalizedNativeCalls.isNotEmpty()) {
            reliabilityStore?.recordToolOutcome(activeRoute.providerId, activeRoute.modelId, true, repairedAnyCall)
        }

        traceRecorder?.appendStep(
            effectiveRunId,
            TraceStepEntry(
                t = System.currentTimeMillis(),
                step = step,
                role = "assistant",
                engine = "native",
                text = rawText.takeIf { it.isNotBlank() },
                toolCalls = resolvedCalls.map { TraceToolCall(it.id, it.name, it.argumentsJson.take(400)) },
                toolsSentCount = activeTools.size,
                toolsSentNames = activeTools.map { it.name },
                usage = TraceUsage(llmStep.inTokens, llmStep.outTokens, llmStep.cacheReadTokens, llmStep.cacheWriteTokens, llmStep.costUsd),
                ms = (System.currentTimeMillis() - stepStartMs).coerceAtLeast(0L)
            )
        )

        if (rawText.isNotBlank() && resolvedCalls.isNotEmpty()) {
            emit(AgentEvent.Thought(step, rawText.take(600)))
        }

        if (resolvedCalls.isNotEmpty()) {
            return executeResolvedToolCalls(
                step = step,
                state = state,
                resolvedCalls = resolvedCalls,
                emittedNative = llmStep.emittedCalls.isNotEmpty(),
                useStructuredFallback = useStructuredFallback,
                budgetCapsEnabled = budgetCapsEnabled,
                rawText = rawText,
                deferredTools = resolvedToolset.deferredTools
            )
        }

        val answerText = when (parsedStructured) {
            is StructuredParseOutcome.FinalAnswer -> parsedStructured.answer
            else -> rawText
        }
        return evaluateFinalStopGate(step, state, answerText, state.activeCompletionEvidence, emptyList(), isExplicitComplete = false)
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentEvent>.executeResolvedToolCalls(
        step: Int,
        state: RunState,
        resolvedCalls: List<Part.ToolCall>,
        emittedNative: Boolean,
        useStructuredFallback: Boolean,
        budgetCapsEnabled: Boolean,
        rawText: String,
        deferredTools: List<ToolSpec>
    ): Boolean {
        val spec = state.spec
        val effectiveRunId = state.effectiveRunId
        val readOnlyCalls = resolvedCalls.filter { ToolCapabilityClassifier.isReadOnly(it.name) }
        val sequentialCalls = resolvedCalls.filterNot { ToolCapabilityClassifier.isReadOnly(it.name) }
        val resultsByCallId = mutableMapOf<String, Part>()
        val useTextResults = useStructuredFallback || !emittedNative

        state.history.add(
            ChatMessage(
                MessageRole.ASSISTANT,
                buildList {
                    if (rawText.isNotEmpty()) add(Part.Text(rawText))
                    if (emittedNative) addAll(resolvedCalls)
                }
            )
        )

        val approvedCallsToRun = mutableListOf<Part.ToolCall>()
        for (call in resolvedCalls) {
            val remaining = if (budgetCapsEnabled) (state.perTaskCap - state.totalCost).coerceAtLeast(0.0) else null
            val verdict = hookEngine.preToolUse(
                runId = effectiveRunId,
                projectId = spec.projectId,
                taskId = spec.taskId,
                employee = spec.employee,
                call = call,
                allowedToolNames = state.allowedToolNames,
                budgetRemainingUsd = remaining,
                safetyMode = state.safetyMode,
                approvedCallSignatures = spec.approvedCallSignatures
            )
            when (verdict) {
                is PreToolVerdict.Allow -> approvedCallsToRun.add(call)
                is PreToolVerdict.Deny -> {
                    val deniedMsg = "BLOCKED by HookEngine (${verdict.ruleKey}): ${verdict.reason}"
                    emit(AgentEvent.ToolFinished(step, call.id, call.name, false, 0L, deniedMsg))
                    resultsByCallId[call.id] = wrapResultPart(call, deniedMsg, false, useTextResults, "hook_engine")
                    if (hookEngine.getViolationCount(effectiveRunId) >= HookEngine.MAX_VIOLATIONS_BEFORE_PAUSE) {
                        val cpId = saveCheckpoint(effectiveRunId, spec, state.history, state.traceEntries, step, state.totalIn, state.totalOut, state.totalCost, "Paused after 3 rule violations.")
                        emit(AgentEvent.Paused(effectiveRunId, cpId, "Paused after 3 rule violations: ${verdict.reason}", canResume = true))
                        return false
                    }
                }
                is PreToolVerdict.NeedsApproval -> {
                    val cpId = saveCheckpoint(effectiveRunId, spec, state.history, state.traceEntries, step - 1, state.totalIn, state.totalOut, state.totalCost, verdict.reason)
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
                    return false
                }
            }
        }

        val parallelTargets = approvedCallsToRun.filter { it in readOnlyCalls }
        if (parallelTargets.isNotEmpty()) {
            parallelTargets.forEach { emit(AgentEvent.ToolStarted(step, it.id, it.name, it.argumentsJson)) }
            val outcomes = executeReadOnlyBatch(parallelTargets, state.readSemaphore, state.effectiveProjectId, spec.taskId ?: effectiveRunId, spec.employee)
            for ((call, outcome, dt) in outcomes) {
                trackSkillViewIfApplicable(call, state)
                val (body, offloadedPath) = finalizeToolResult(
                    effectiveRunId, spec, step, call, outcome, dt, rawText, state.toolSigCounts, state.traceEntries
                )
                emit(AgentEvent.ToolFinished(step, call.id, call.name, outcome.success, dt, body.take(300), offloadedPath))
                resultsByCallId[call.id] = wrapResultPart(call, body, outcome.success, useTextResults, outcome.source)
            }
        }

        val seqTargets = approvedCallsToRun.filter { it in sequentialCalls }
        var completeRequested: CompletionEvidence? = null
        var stepMadeStateChange = false
        for (call in seqTargets) {
            emit(AgentEvent.ToolStarted(step, call.id, call.name, call.argumentsJson))
            val t0 = System.currentTimeMillis()
            when (call.name.trim()) {
                "tool.search" -> {
                    val (outText, dt) = runToolSearch(call, deferredTools, state.unlockedToolNames, t0)
                    state.traceEntries.add(ToolCallTraceEntry(step, "tool.search", "toolset_resolver", call.argumentsJson, dt, true, outText.take(300)))
                    emit(AgentEvent.ToolFinished(step, call.id, "tool.search", true, dt, outText.take(300)))
                    resultsByCallId[call.id] = wrapResultPart(call, outText, true, useTextResults, "toolset_resolver")
                }
                "company.handbook.read" -> {
                    val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                    val hb = state.handbook.ifBlank { "Company handbook is empty." }
                    state.traceEntries.add(ToolCallTraceEntry(step, "company.handbook.read", "organization_repo", call.argumentsJson, dt, true, hb.take(300)))
                    emit(AgentEvent.ToolFinished(step, call.id, "company.handbook.read", true, dt, hb.take(300)))
                    resultsByCallId[call.id] = wrapResultPart(call, hb, true, useTextResults, "organization_repo")
                }
                "todo.manage" -> {
                    stepMadeStateChange = true
                    val (outText, updated) = handleTodoManage(state.todoScopeKey, call.argumentsJson)
                    val newlyDone = updated.filter { it.status == "done" && it.itemId !in state.completedTodoIds }
                    if (newlyDone.isNotEmpty()) {
                        newlyDone.forEach { state.completedTodoIds.add(it.itemId) }
                        state.lastTodoDoneStep = step
                        if (workspaceCheckpointManager != null) {
                            val activeBk = runCatching { runtimeManager?.activeBackendFor(state.effectiveProjectId) }.getOrNull() ?: executionBackend
                            workspaceCheckpointManager.createCheckpoint(
                                projectId = state.effectiveProjectId,
                                label = "todo: ${newlyDone.joinToString(", ") { it.text.take(30) }}",
                                backend = activeBk,
                                runtimeFacts = state.cachedRuntimeFacts
                            )
                        }
                    }
                    val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                    emit(AgentEvent.TodoUpdated(updated))
                    state.traceEntries.add(ToolCallTraceEntry(step, "todo.manage", "room_agent_todos", call.argumentsJson, dt, true, outText.take(300)))
                    emit(AgentEvent.ToolFinished(step, call.id, "todo.manage", true, dt, outText.take(300)))
                    resultsByCallId[call.id] = wrapResultPart(call, outText, true, useTextResults, "room_agent_todos")
                }
                "plan.propose" -> {
                    if (spec.planMode && !spec.planApproved) {
                        handlePlanProposePause(step, state, call, t0)
                        return false
                    } else {
                        val outcome = executeMutatingToolAndTrace(
                            effectiveRunId, state.effectiveProjectId, spec, step, call, rawText, state.toolSigCounts, state.traceEntries
                        )
                        if (outcome.success) stepMadeStateChange = true
                        emit(AgentEvent.ToolFinished(step, call.id, call.name, outcome.success, outcome.durationMs, outcome.body.take(300), outcome.offloadedPath))
                        resultsByCallId[call.id] = wrapResultPart(call, outcome.body, outcome.success, useTextResults, outcome.source)
                    }
                }
                "ask_user" -> {
                    val outcome = handleAskUserClarify(step, state, call, t0, useTextResults)
                    if (outcome == null) {
                        return false
                    }
                    resultsByCallId[call.id] = outcome
                }
                "task.complete" -> {
                    val parsed = parseCompletionEvidence(call.argumentsJson)
                    completeRequested = parsed
                    val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                    state.traceEntries.add(ToolCallTraceEntry(step, "task.complete", "agent_runtime", call.argumentsJson, dt, true, parsed.summary.take(300)))
                    emit(AgentEvent.ToolFinished(step, call.id, "task.complete", true, dt, parsed.summary.take(300)))
                    resultsByCallId[call.id] = wrapResultPart(call, "Completion requested. Running Stop gate verification...", true, useTextResults, "agent_runtime")
                }
                else -> {
                    if (workspaceCheckpointManager != null && state.riskyCheckpointDoneForStep != step &&
                        call.name in setOf("shell.exec", "termux.exec", "code.run", "file.multi_edit", "file.patch")
                    ) {
                        state.riskyCheckpointDoneForStep = step
                        val activeBk = runCatching { runtimeManager?.activeBackendFor(state.effectiveProjectId) }.getOrNull() ?: executionBackend
                        workspaceCheckpointManager.createCheckpoint(
                            projectId = state.effectiveProjectId,
                            label = "pre-risky: ${call.name}",
                            backend = activeBk,
                            runtimeFacts = state.cachedRuntimeFacts
                        )
                    }
                    val outcome = executeMutatingToolAndTrace(
                        effectiveRunId, state.effectiveProjectId, spec, step, call, rawText, state.toolSigCounts, state.traceEntries
                    )
                    if (outcome.success) stepMadeStateChange = true
                    emit(AgentEvent.ToolFinished(step, call.id, call.name, outcome.success, outcome.durationMs, outcome.body.take(300), outcome.offloadedPath))
                    resultsByCallId[call.id] = wrapResultPart(call, outcome.body, outcome.success, useTextResults, outcome.source)
                }
            }
        }

        if (stepMadeStateChange) state.stepsWithoutProgress = 0 else state.stepsWithoutProgress++
        val stallWarning = hookEngine.evaluateStallWarning(
            effectiveRunId, spec.projectId, spec.taskId, spec.employee.id, state.todoScopeKey, state.stepsWithoutProgress
        )
        if (stallWarning != null) {
            state.stepsWithoutProgress = 0
            state.history.add(ChatMessage(MessageRole.USER, listOf(Part.Text("STALL WARNING: $stallWarning"))))
            traceRecorder?.appendStep(
                effectiveRunId,
                TraceStepEntry(t = System.currentTimeMillis(), step = step, role = "hook", hookVerdicts = listOf("stall_detected_soft: $stallWarning"))
            )
        }

        val orderedResultParts = resolvedCalls.mapNotNull { resultsByCallId[it.id] }
        if (orderedResultParts.isNotEmpty()) {
            state.history.add(ChatMessage(if (useTextResults) MessageRole.USER else MessageRole.TOOL, orderedResultParts))
        }

        if (completeRequested != null) {
            state.activeCompletionEvidence = completeRequested
            val verifierResults = runIndependentVerifiers(state.effectiveProjectId, completeRequested, state.traceEntries, state.pinnedRulesBlock)
            return evaluateFinalStopGate(step, state, completeRequested.summary, completeRequested, verifierResults, isExplicitComplete = true)
        }
        return true
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentEvent>.evaluateFinalStopGate(
        step: Int,
        state: RunState,
        answerText: String,
        evidence: CompletionEvidence?,
        verifierResults: List<VerifierCheckResult>,
        isExplicitComplete: Boolean
    ): Boolean {
        val spec = state.spec
        val verdict = hookEngine.evaluateStopGate(
            runId = state.effectiveRunId,
            projectId = spec.projectId,
            taskId = spec.taskId,
            employeeId = spec.employee.id,
            todoScopeKey = state.todoScopeKey,
            finalText = answerText,
            completionEvidence = evidence,
            traceEntries = state.traceEntries,
            userLanguageHint = spec.replyLanguageHint,
            toolsAvailable = state.mergedTools.isNotEmpty(),
            priorNudgeCount = state.nudgeCount,
            requireFileEvidenceIfFileTask = spec.requireFileEvidence,
            verifierResults = verifierResults
        )
        if (isExplicitComplete) {
            traceRecorder?.appendStep(
                state.effectiveRunId,
                TraceStepEntry(
                    t = System.currentTimeMillis(),
                    step = step,
                    role = "hook",
                    hookVerdicts = verifierResults.map { "${it.verifier}: ${if (it.passed) "PASS" else "FAIL"} (${it.detail.take(180)})" } + listOf("stop_gate: ${verdict::class.simpleName}")
                )
            )
        }
        return when (verdict) {
            is StopVerdict.Allow -> {
                state.existingCheckpoint?.let { database.agentV5Dao().updateCheckpointStatus(it.id, "COMPLETED", System.currentTimeMillis()) }
                if (runtimeManager != null && workspaceManager != null) {
                    runCatching { runtimeManager.mirrorRemoteOutputsToLocal(state.effectiveProjectId, workspaceManager) }
                }
                val summary = if (isExplicitComplete) answerText else (answerText.lineSequence().firstOrNull { it.isNotBlank() }?.take(200) ?: answerText.take(200))
                runPostRunLearningAndRecall(state, stepRoutesOrNull = null, gatePassed = true, gateDetail = "Allow", summary = summary)
                emit(
                    AgentEvent.Completed(
                        runId = state.effectiveRunId,
                        summary = summary,
                        finalAnswer = answerText,
                        modelUsed = state.lastModelUsed,
                        usedFallback = state.usedAnyFallback,
                        stepsTaken = step,
                        totalInTokens = state.totalIn,
                        totalOutTokens = state.totalOut,
                        totalCostUsd = state.totalCost,
                        traceEntries = state.traceEntries,
                        evidence = evidence
                    )
                )
                false
            }
            is StopVerdict.Nudge -> {
                state.nudgeCount++
                if (!isExplicitComplete) {
                    state.history.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text(answerText))))
                }
                val nudgeMsg = if (isExplicitComplete) {
                    "COMPLETION GATE FAILED: ${verdict.reason}. Fix every missing item using tools, then call `task.complete` again."
                } else {
                    "COMPLETION GATE: ${verdict.reason}. Execute the required tool call(s) now instead of only describing them, then reply or call `task.complete`."
                }
                state.history.add(ChatMessage(MessageRole.USER, listOf(Part.Text(nudgeMsg))))
                true
            }
            is StopVerdict.PauseForViolations -> {
                runPostRunLearningAndRecall(state, stepRoutesOrNull = null, gatePassed = false, gateDetail = verdict.reason, summary = answerText)
                val cpId = saveCheckpoint(state.effectiveRunId, spec, state.history, state.traceEntries, step, state.totalIn, state.totalOut, state.totalCost, verdict.reason)
                emit(AgentEvent.Paused(state.effectiveRunId, cpId, verdict.reason, canResume = true, missingItems = verdict.missingItems))
                false
            }
        }
    }

    private fun trackSkillViewIfApplicable(call: Part.ToolCall, state: RunState) {
        if (call.name == "skill.view" || call.name == "skill.read") {
            val obj = runCatching { json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
            val skillName = (obj?.get("name") as? JsonPrimitive)?.content?.trim().orEmpty()
            if (skillName.isNotBlank()) state.skillsViewed.add(skillName)
        }
    }

    private suspend fun runContextCompactionV2(
        step: Int,
        stepRoutes: com.example.domain.models.ResolvedEmployeeRoutes,
        systemPrompt: String,
        todoBlock: String,
        contextWindow: Int,
        state: RunState
    ): CompactionResult {
        val lowCost = database.storageDao().getSetting(ContextManager.KEY_LOW_COST_MODE) == "true"
        val customThreshold = database.storageDao().getSetting(ContextManager.KEY_CONTEXT_THRESHOLD)?.toDoubleOrNull()
            ?: ContextManager.COMPACT_THRESHOLD_RATIO
        val auxSummariser = ContextSummariser { prompt, maxTokens, temp ->
            val buf = StringBuilder()
            var auxIn = 0
            var auxOut = 0
            var auxCost = 0.0
            fallbackExecutor.execute(
                routes = stepRoutes,
                requestFactory = { route ->
                    LlmRequest(
                        model = route.modelId,
                        messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text(prompt)))),
                        tools = emptyList(),
                        temperature = temp,
                        maxTokens = maxTokens
                    )
                }
            ).collect { ev ->
                when (ev) {
                    is StreamEvent.TextDelta -> buf.append(ev.text)
                    is StreamEvent.Usage -> {
                        auxIn = ev.inTokens
                        auxOut = ev.outTokens
                        auxCost = ev.costUsd
                    }
                    else -> Unit
                }
            }
            traceRecorder?.appendStep(
                state.effectiveRunId,
                TraceStepEntry(
                    t = System.currentTimeMillis(),
                    step = step,
                    role = "aux",
                    engine = "native",
                    text = "compaction_summary (${buf.length} chars)",
                    usage = TraceUsage(auxIn, auxOut, 0, 0, auxCost)
                )
            )
            state.totalIn += auxIn
            state.totalOut += auxOut
            state.totalCost += auxCost
            buf.toString().trim().takeIf { it.isNotBlank() }
        }
        return ContextManager.compactWithSummariser(
            goal = state.spec.goal,
            acceptanceCriteria = state.spec.acceptanceCriteria,
            todoChecklist = todoBlock,
            pinnedRules = state.pinnedRulesBlock,
            pinnedTokens = PromptAssembler.approxTokens(systemPrompt),
            history = state.history,
            contextWindow = contextWindow,
            workspaceRoot = workspaceRoot,
            projectId = state.spec.projectId,
            existingSummary = state.lastSummaryText,
            priorCompactedCount = state.totalCompactedMessages,
            thresholdRatio = customThreshold,
            lowCostMode = lowCost,
            summariser = auxSummariser,
            onFallbackViolation = { reason ->
                runCatching {
                    database.agentV5Dao().insertViolation(
                        com.example.data.room.entity.RuleViolationEntity(
                            id = UUID.randomUUID().toString(),
                            runId = state.effectiveRunId,
                            projectId = state.spec.projectId,
                            taskId = state.spec.taskId,
                            employeeId = state.spec.employee.id,
                            hookStage = "POST_TOOL_USE",
                            ruleKey = "compaction_fallback",
                            detail = "Summariser fallback to HeuristicCompactor: $reason",
                            severity = "WARN",
                            createdAt = System.currentTimeMillis()
                        )
                    )
                }
            }
        )
    }

    private suspend fun runPostRunLearningAndRecall(
        state: RunState,
        stepRoutesOrNull: com.example.domain.models.ResolvedEmployeeRoutes?,
        gatePassed: Boolean,
        gateDetail: String,
        summary: String
    ) {
        if (state.skillsViewed.isNotEmpty()) {
            runCatching { skillManager?.recordSkillUsageByName(state.skillsViewed.toList(), gatePassed) }
        }
        runCatching {
            hermesMemoryEngine?.indexSessionEntry(
                runId = state.effectiveRunId,
                kind = "SUMMARY",
                title = state.spec.goal.take(100),
                content = "${state.spec.goal}\n${summary.take(1_500)}"
            )
        }
        val reflector = reflectionService ?: return
        val hasCorr = com.example.domain.learning.CorrectionDetector.hasCorrection(state.spec.goal) ||
            state.spec.initialHistory.any { m ->
                m.role == MessageRole.USER && m.parts.any {
                    it is Part.Text && com.example.domain.learning.CorrectionDetector.hasCorrection(it.text)
                }
            }
        val hasRem = com.example.domain.learning.CorrectionDetector.hasRememberRequest(state.spec.goal)
        val hadErrRecovery = state.traceEntries.zipWithNext().any { (a, b) -> !a.success && b.success }
        val routes = stepRoutesOrNull ?: state.initialRoutes
        val digest = com.example.domain.learning.ReflectionRunDigest(
            runId = state.effectiveRunId,
            goal = state.spec.goal,
            gatePassed = gatePassed,
            gateVerdictDetail = gateDetail,
            toolCallsCount = state.traceEntries.size,
            hadErrorThenRecovery = hadErrRecovery,
            hasCorrection = hasCorr,
            hasRememberRequest = hasRem,
            compactionsCount = state.compactionsCount,
            toolSummaryLines = state.traceEntries.map { "${it.tool}(${it.argumentsJson.take(40)}) -> ${if (it.success) "ok" else "err"}" },
            errorFixes = state.traceEntries.filter { !it.success }.map { "${it.tool}: ${it.outputPreview.take(120)}" },
            finalSummary = summary,
            skillsUsed = state.skillsViewed.map { it to gatePassed },
            workspaceRootPath = workspaceRoot?.absolutePath.orEmpty()
        )
        runCatching {
            reflector.reflectAfterRun(
                digest = digest,
                llm = com.example.domain.learning.ReflectionLlm { prompt ->
                    val buf = StringBuilder()
                    var auxIn = 0
                    var auxOut = 0
                    var auxCost = 0.0
                    fallbackExecutor.execute(
                        routes = routes,
                        requestFactory = { route ->
                            LlmRequest(
                                model = route.modelId,
                                messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text(prompt)))),
                                tools = emptyList(),
                                temperature = 0.0,
                                maxTokens = 900
                            )
                        }
                    ).collect { ev ->
                        when (ev) {
                            is StreamEvent.TextDelta -> buf.append(ev.text)
                            is StreamEvent.Usage -> {
                                auxIn = ev.inTokens
                                auxOut = ev.outTokens
                                auxCost = ev.costUsd
                            }
                            else -> Unit
                        }
                    }
                    traceRecorder?.appendStep(
                        state.effectiveRunId,
                        TraceStepEntry(
                            t = System.currentTimeMillis(),
                            step = state.lastStepReached,
                            role = "aux",
                            engine = "native",
                            text = "reflection (${buf.length} chars)",
                            usage = TraceUsage(auxIn, auxOut, 0, 0, auxCost)
                        )
                    )
                    buf.toString().takeIf { it.isNotBlank() }
                }
            )
        }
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

    private data class LlmStepOutcome(
        val rawText: String,
        val emittedCalls: List<Part.ToolCall>,
        val inTokens: Int,
        val outTokens: Int,
        val cacheReadTokens: Int,
        val cacheWriteTokens: Int,
        val costUsd: Double,
        val error: String?,
        val finishReason: String?,
        val activeRoute: ModelRoute,
        val lastModelUsed: String,
        val usedFallback: Boolean
    )

    private data class MutatingToolOutcome(
        val success: Boolean,
        val durationMs: Long,
        val body: String,
        val source: String,
        val offloadedPath: String?
    )

    private fun estimateHistoryTokens(history: List<ChatMessage>): Int = history.sumOf { msg ->
        msg.parts.sumOf { part ->
            when (part) {
                is Part.Text -> PromptAssembler.approxTokens(part.text)
                is Part.ToolCall -> PromptAssembler.approxTokens(part.name) + PromptAssembler.approxTokens(part.argumentsJson)
                is Part.ToolResult -> PromptAssembler.approxTokens(part.content)
                is Part.File -> PromptAssembler.approxTokens(part.contentOrUri)
                is Part.Image -> 256
            }
        }
    }

    private suspend fun executeLlmStep(
        stepRoutes: com.example.domain.models.ResolvedEmployeeRoutes,
        stepPrimary: ModelRoute,
        requestMessages: List<ChatMessage>,
        tools: List<ToolSpec>,
        emitDelta: suspend (String) -> Unit
    ): LlmStepOutcome {
        val textBuffer = StringBuilder()
        val emittedCalls = mutableListOf<Part.ToolCall>()
        var stepIn = 0
        var stepOut = 0
        var stepCacheRead = 0
        var stepCacheWrite = 0
        var stepCost = 0.0
        var stepError: String? = null
        var finishReason: String? = null
        var activeRoute = stepPrimary
        var lastModel = stepPrimary.modelId
        var usedFallback = false

        fallbackExecutor.execute(
            routes = stepRoutes,
            requestFactory = { route ->
                LlmRequest(
                    model = route.modelId,
                    messages = requestMessages,
                    tools = tools,
                    temperature = stepRoutes.temperature
                )
            },
            onRouteActivated = { route, fallback ->
                activeRoute = route
                lastModel = route.modelId
                if (fallback) usedFallback = true
            }
        ).collect { ev ->
            when (ev) {
                is StreamEvent.TextDelta -> {
                    textBuffer.append(ev.text)
                    emitDelta(ev.text)
                }
                is StreamEvent.ToolCall -> emittedCalls.add(Part.ToolCall(ev.id, ev.name, ev.argumentsJson))
                is StreamEvent.Usage -> {
                    stepIn = ev.inTokens
                    stepOut = ev.outTokens
                    stepCacheRead = ev.cacheReadTokens
                    stepCacheWrite = ev.cacheWriteTokens
                    stepCost = ev.costUsd
                }
                is StreamEvent.Done -> finishReason = ev.finishReason
                is StreamEvent.Error -> stepError = ev.message
            }
        }

        return LlmStepOutcome(
            rawText = textBuffer.toString().trim(),
            emittedCalls = emittedCalls,
            inTokens = stepIn,
            outTokens = stepOut,
            cacheReadTokens = stepCacheRead,
            cacheWriteTokens = stepCacheWrite,
            costUsd = stepCost,
            error = stepError,
            finishReason = finishReason,
            activeRoute = activeRoute,
            lastModelUsed = lastModel,
            usedFallback = usedFallback
        )
    }

    private fun resolveEffectiveStepCost(
        stepCost: Double,
        stepIn: Int,
        stepOut: Int,
        activeRoute: ModelRoute,
        caps: ProviderCapabilities,
        liveProviders: List<com.example.domain.repository.ProviderWithDetails>
    ): Double {
        if (stepCost > 0.0) return stepCost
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
        return ModelPricingCatalog.estimateCostUsd(stepIn, stepOut, pricing.inputPricePer1M, pricing.outputPricePer1M)
    }

    private suspend fun executeReadOnlyBatch(
        parallelTargets: List<Part.ToolCall>,
        readSemaphore: Semaphore,
        effectiveProjectId: String,
        taskKey: String,
        employee: EmployeeEntity
    ): List<Triple<Part.ToolCall, ToolExecutionOutcome, Long>> = coroutineScope {
        parallelTargets.map { call ->
            async {
                readSemaphore.withPermit {
                    val t0 = System.currentTimeMillis()
                    val out = toolExecutor.executeTool(effectiveProjectId, taskKey, employee, call)
                    val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
                    Triple(call, out, dt)
                }
            }
        }.awaitAll()
    }

    private suspend fun finalizeToolResult(
        effectiveRunId: String,
        spec: RunSpec,
        step: Int,
        call: Part.ToolCall,
        outcome: ToolExecutionOutcome,
        dt: Long,
        rawText: String,
        toolSigCounts: MutableMap<String, Int>,
        traceEntries: MutableList<ToolCallTraceEntry>
    ): Pair<String, String?> {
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
        return body to post.offloadedPath
    }

    private fun runToolSearch(
        call: Part.ToolCall,
        deferredTools: List<ToolSpec>,
        unlockedToolNames: MutableSet<String>,
        t0: Long
    ): Pair<String, Long> {
        val argsObj = runCatching { json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
        val query = (argsObj?.get("query") as? JsonPrimitive)?.content.orEmpty()
        val matches = ToolsetResolver.searchDeferred(query, deferredTools)
        matches.forEach { unlockedToolNames.add(it.name) }
        val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
        val outText = if (matches.isEmpty()) {
            "No additional deferred tools matched '$query'."
        } else {
            "Enabled ${matches.size} tool(s) for next steps:\n" +
                matches.joinToString("\n") { "- ${it.name}: ${it.description}" }
        }
        return outText to dt
    }

    private suspend fun executeMutatingToolAndTrace(
        effectiveRunId: String,
        effectiveProjectId: String,
        spec: RunSpec,
        step: Int,
        call: Part.ToolCall,
        rawText: String,
        toolSigCounts: MutableMap<String, Int>,
        traceEntries: MutableList<ToolCallTraceEntry>
    ): MutatingToolOutcome {
        val t0 = System.currentTimeMillis()
        val out = toolExecutor.executeTool(effectiveProjectId, spec.taskId ?: effectiveRunId, spec.employee, call)
        val formattedOut = if (out.success) out.content else ToolCallRepair.formatToolError(
            call.name,
            out.content,
            workspaceRoot?.let { java.io.File(it, "projects/$effectiveProjectId") }
        )
        val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
        val sig = "${call.name.trim()}:${call.argumentsJson.trim()}"
        val rep = (toolSigCounts[sig] ?: 0) + 1
        toolSigCounts[sig] = rep
        val post = hookEngine.postToolUse(
            effectiveRunId, spec.projectId, spec.taskId, spec.employee.id,
            call.name, formattedOut, out.success, rep
        )
        val body = if (post.loopWarning != null) "${post.sanitizedContent}\n\n[${post.loopWarning}]" else post.sanitizedContent
        traceEntries.add(
            ToolCallTraceEntry(step, call.name, out.source, call.argumentsJson, dt, out.success, body.take(400), rawText.take(240).takeIf { it.isNotBlank() })
        )
        traceRecorder?.appendStep(
            effectiveRunId,
            TraceStepEntry(
                t = System.currentTimeMillis(),
                step = step,
                role = "tool",
                toolResults = listOf(TraceToolResult(call.id, call.name, out.success, body.take(2_000), post.offloadedPath, dt)),
                hookVerdicts = listOfNotNull(post.threatWarning, post.loopWarning),
                ms = dt
            )
        )
        return MutatingToolOutcome(out.success, dt, body, out.source, post.offloadedPath)
    }

    private suspend fun runIndependentVerifiers(
        effectiveProjectId: String,
        evidence: CompletionEvidence,
        traceEntries: List<ToolCallTraceEntry>,
        projectRulesText: String
    ): List<VerifierCheckResult> = buildList {
        val projDir = workspaceRoot?.let { java.io.File(it, "projects/$effectiveProjectId") }
        // 1. Verify claimed files independently
        for (fileRef in evidence.files) {
            val cleanRef = fileRef.removePrefix("/")
            val target = runCatching {
                workspaceManager?.resolvePhysicalFile(effectiveProjectId, cleanRef)?.takeIf { it.exists() }
            }.getOrNull()
                ?: workspaceRoot?.let { java.io.File(it, "$effectiveProjectId/latest/$cleanRef") }?.takeIf { it.exists() }
                ?: workspaceRoot?.let { java.io.File(it, "$effectiveProjectId/$cleanRef") }?.takeIf { it.exists() }
                ?: projDir?.let { java.io.File(it, cleanRef) }
            if (target != null && (target.exists() || !fileRef.startsWith("/"))) {
                add(VerifierGate.verifyFile(target))
            }
        }
        // 2. Verify claimed URLs against trace
        if (evidence.urls.isNotEmpty()) {
            add(VerifierGate.verifyUrls(evidence.urls, traceEntries))
        }
        // 3. Run project test command if configured in PROJECT_RULES.md or detectable when executionBackend is provided
        val backend = runCatching { runtimeManager?.activeBackendFor(effectiveProjectId) }.getOrNull() ?: executionBackend
        if (backend != null && projDir != null && projDir.exists()) {
            val testCmd = VerifierGate.detectTestCommand(projDir, projectRulesText)
            if (testCmd != null) {
                add(VerifierGate.verifyTestCommand(testCmd, projDir, backend))
            }
        }
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentEvent>.checkStopAndDrainSteers(
        step: Int,
        state: RunState
    ): Boolean {
        val ctrl = steeringController ?: return true
        val runId = state.effectiveRunId
        if (ctrl.isStopRequested(runId)) {
            val reason = "Stopped safely by Chairman before step $step."
            val cpId = saveCheckpoint(
                runId, state.spec, state.history, state.traceEntries, (step - 1).coerceAtLeast(0),
                state.totalIn, state.totalOut, state.totalCost, reason
            )
            traceRecorder?.appendStep(
                runId,
                TraceStepEntry(t = System.currentTimeMillis(), step = (step - 1).coerceAtLeast(0), role = "hook", text = "stopped_safely_by_user")
            )
            emit(AgentEvent.Checkpoint(cpId, (step - 1).coerceAtLeast(0), reason))
            emit(AgentEvent.Paused(runId, cpId, reason, canResume = true))
            return false
        }
        val steers = ctrl.drainSteers(runId)
        if (steers.isNotEmpty()) {
            val combined = steers.joinToString("\n") { "[CHAIRMAN STEER]: $it" }
            state.history.add(ChatMessage(MessageRole.USER, listOf(Part.Text(combined))))
            emit(AgentEvent.Thought(step, "Steering received: ${steers.joinToString(" | ").take(200)}"))
            traceRecorder?.appendStep(
                runId,
                TraceStepEntry(t = System.currentTimeMillis(), step = step, role = "user", text = combined)
            )
        }
        return true
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentEvent>.tryAutoExtendStepBudget(
        step: Int,
        state: RunState
    ): Boolean {
        if (state.currentEndStep >= state.hardEndStep) return false
        val todos = runCatching { database.agentV5Dao().getTodos(state.todoScopeKey) }.getOrDefault(emptyList())
        val hasAnyDone = todos.any { it.status == "done" }
        val recentTodoProgress = hasAnyDone && state.lastTodoDoneStep >= (state.currentEndStep - RECENT_TODO_WINDOW_STEPS)
        if (!recentTodoProgress) return false

        val prevCap = state.currentEndStep
        val nextCap = minOf(state.currentEndStep + STEP_EXTENSION_INCREMENT, state.hardEndStep)
        if (nextCap <= prevCap) return false
        state.currentEndStep = nextCap
        val msg = "Auto-extended step budget ($prevCap -> $nextCap) because todo progress continued recently."
        emit(AgentEvent.Thought(step, msg))
        traceRecorder?.appendStep(
            state.effectiveRunId,
            TraceStepEntry(t = System.currentTimeMillis(), step = step, role = "hook", text = msg)
        )
        return true
    }

    private suspend fun seedApprovedPlanTodos(scopeKey: String, plan: PlanArtifact): List<AgentTodoEntity> {
        if (plan.steps.isEmpty()) return emptyList()
        val dao = database.agentV5Dao()
        val existing = runCatching { dao.getTodos(scopeKey) }.getOrDefault(emptyList())
        if (existing.isNotEmpty()) return existing
        val now = System.currentTimeMillis()
        val items = plan.steps.mapIndexed { idx, stepText ->
            val itemId = "plan_${idx + 1}"
            AgentTodoEntity(
                id = "$scopeKey:$itemId",
                scopeKey = scopeKey,
                itemId = itemId,
                text = stepText.trim(),
                status = if (idx == 0) "in_progress" else "pending",
                note = "From approved plan: ${plan.title}",
                sortOrder = idx,
                updatedAt = now
            )
        }
        dao.upsertTodos(items)
        return items
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentEvent>.handlePlanProposePause(
        step: Int,
        state: RunState,
        call: Part.ToolCall,
        t0: Long
    ) {
        val obj = runCatching { json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
        val title = (obj?.get("title") as? JsonPrimitive)?.content?.trim().orEmpty().ifEmpty { "Execution Plan" }
        val steps = (obj?.get("steps") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
            .ifEmpty { listOf("Inspect workspace and execute task goal") }
        val files = (obj?.get("files_likely_touched") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        val cmds = (obj?.get("commands_to_run") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
            .orEmpty()
        val plan = PlanArtifact(
            planId = "plan_${UUID.randomUUID().toString().take(8)}",
            title = title,
            steps = steps,
            filesLikelyTouched = files,
            commandsToRun = cmds,
            estimatedSteps = maxOf(steps.size * 2, 4),
            estimatedCostUsd = (steps.size * 0.015).coerceAtLeast(0.02)
        )
        val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
        state.traceEntries.add(
            ToolCallTraceEntry(step, "plan.propose", "plan_mode", call.argumentsJson, dt, true, "Plan '$title' (${steps.size} steps)")
        )
        emit(AgentEvent.ToolFinished(step, call.id, "plan.propose", true, dt, "Plan '$title' (${steps.size} steps)"))
        val cpId = saveCheckpoint(
            state.effectiveRunId, state.spec, state.history, state.traceEntries, step,
            state.totalIn, state.totalOut, state.totalCost, "Plan awaiting approval: $title"
        )
        emit(AgentEvent.Checkpoint(cpId, step, "Plan awaiting approval: $title"))
        emit(AgentEvent.PlanProposed(state.effectiveRunId, cpId, plan))
        emit(AgentEvent.Paused(state.effectiveRunId, cpId, "Plan ready for Chairman approval: $title", canResume = true))
    }

    private suspend fun kotlinx.coroutines.flow.FlowCollector<AgentEvent>.handleAskUserClarify(
        step: Int,
        state: RunState,
        call: Part.ToolCall,
        t0: Long,
        useTextResults: Boolean
    ): Part? {
        val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
        if (state.clarificationsAsked >= 1) {
            val cappedMsg = "Clarification cap reached (max 1 question per run). Proceed using the best recommended default."
            state.traceEntries.add(ToolCallTraceEntry(step, "ask_user", "clarify_policy", call.argumentsJson, dt, false, cappedMsg))
            emit(AgentEvent.ToolFinished(step, call.id, "ask_user", false, dt, cappedMsg))
            return wrapResultPart(call, cappedMsg, false, useTextResults, "clarify_policy")
        }
        state.clarificationsAsked++
        val argsObj = runCatching { json.parseToJsonElement(call.argumentsJson) as? JsonObject }.getOrNull()
        val question = (argsObj?.get("question") as? JsonPrimitive)?.content?.trim().orEmpty()
            .ifEmpty { "Clarification needed from Chairman." }
        val rawOpts = (argsObj?.get("options") as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
            ?.distinct()
            .orEmpty()
        val normalizedOpts = when {
            rawOpts.size >= 4 -> rawOpts.take(4)
            rawOpts.size >= 2 -> rawOpts
            rawOpts.size == 1 -> listOf(rawOpts.first(), "Skip / keep standard behavior")
            else -> listOf("Proceed with recommended default", "Stop and clarify manually")
        }
        val requestedDefault = (argsObj?.get("default_option") as? JsonPrimitive)?.content?.trim()
        val defaultOpt = normalizedOpts.firstOrNull { it.equals(requestedDefault, ignoreCase = true) }
            ?: normalizedOpts.first()

        if (state.spec.isBackgroundRun) {
            val autoMsg = "[DEFAULT SELECTED: $defaultOpt] Background run proceeded automatically without blocking on Chairman clarification ('$question')."
            state.traceEntries.add(ToolCallTraceEntry(step, "ask_user", "clarify_policy", call.argumentsJson, dt, true, autoMsg))
            emit(AgentEvent.Thought(step, autoMsg))
            emit(AgentEvent.ToolFinished(step, call.id, "ask_user", true, dt, autoMsg))
            return wrapResultPart(call, autoMsg, true, useTextResults, "clarify_policy")
        }

        val patienceSec = runCatching {
            database.storageDao().getSetting(KEY_CLARIFY_PATIENCE_SEC)?.toIntOrNull()?.coerceIn(5, 300)
        }.getOrNull() ?: DEFAULT_CLARIFY_PATIENCE_SEC
        val cpId = saveCheckpoint(
            state.effectiveRunId, state.spec, state.history, state.traceEntries, step,
            state.totalIn, state.totalOut, state.totalCost, question
        )
        emit(AgentEvent.Checkpoint(cpId, step, question))
        emit(
            AgentEvent.NeedsClarification(
                runId = state.effectiveRunId,
                checkpointId = cpId,
                question = question,
                options = normalizedOpts,
                defaultOption = defaultOpt,
                patienceSeconds = patienceSec
            )
        )
        emit(AgentEvent.Paused(state.effectiveRunId, cpId, question, canResume = true))
        return null
    }
}
