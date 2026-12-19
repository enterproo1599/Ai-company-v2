package com.example.domain.eval

import android.content.Context
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.engine.AgentEvent
import com.example.domain.engine.AgentRuntime
import com.example.domain.engine.ExecutionBackend
import com.example.domain.engine.RunMode
import com.example.domain.engine.RunSpec
import com.example.domain.engine.RuntimeFacts
import com.example.domain.engine.VerifierGate
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

data class EvalSuiteProgress(
    val completed: Int,
    val total: Int,
    val currentScenarioId: String,
    val spentUsd: Double,
    val latestRecord: EvalRunRecord? = null,
    val budgetCapHit: Boolean = false
)

/**
 * Real-model Evaluation Harness ("Quality Lab", Phase A2).
 * Runs scenarios through the real AgentRuntime in isolated temp workspaces and evaluates
 * deterministic checks via the active ExecutionBackend.
 * Persists records to `<workspace>/evals/eval_runs.jsonl` until Room v6 migration in Phase D.
 */
class EvalRunner(
    private val agentRuntime: AgentRuntime,
    private val executionBackend: ExecutionBackend,
    private val workspaceRoot: File,
    private val reliabilityStore: ModelReliabilityStore? = null,
    private val v6Dao: com.example.data.room.dao.V6Dao? = null
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val arabicRegex = Regex("[\\u0600-\\u06FF]")
    private val latinRegex = Regex("[A-Za-z]")

    fun loadScenariosFromAssets(context: Context): List<EvalScenarioSpec> {
        val dir = "evals"
        val names = runCatching { context.assets.list(dir)?.filter { it.endsWith(".json") }?.sorted() }
            .getOrNull().orEmpty()
        return names.mapNotNull { fileName ->
            runCatching {
                val raw = context.assets.open("$dir/$fileName").bufferedReader().use { it.readText() }
                json.decodeFromString<EvalScenarioSpec>(raw)
            }.getOrNull()
        }
    }

    fun estimateMaxSuiteCostUsd(
        scenarios: List<EvalScenarioSpec>,
        inputPricePer1M: Double,
        outputPricePer1M: Double,
        avgTokensPerStepIn: Int = 2_000,
        avgTokensPerStepOut: Int = 400
    ): Double {
        return scenarios.sumOf { s ->
            val inCost = (s.maxSteps * avgTokensPerStepIn / 1_000_000.0) * inputPricePer1M.coerceAtLeast(0.0)
            val outCost = (s.maxSteps * avgTokensPerStepOut / 1_000_000.0) * outputPricePer1M.coerceAtLeast(0.0)
            inCost + outCost
        }
    }

    fun runSuite(
        providerId: String,
        modelId: String,
        employee: EmployeeEntity,
        scenarios: List<EvalScenarioSpec>,
        runtimeFacts: RuntimeFacts = RuntimeFacts(),
        suiteBudgetCapUsd: Double = DEFAULT_SUITE_BUDGET_CAP_USD,
        tagsFilter: Set<String> = emptySet()
    ): Flow<EvalSuiteProgress> = flow {
        val selected = if (tagsFilter.isEmpty()) scenarios else scenarios.filter { it.tag in tagsFilter }
        val suiteId = "eval_${UUID.randomUUID().toString().take(8)}"
        var spentUsd = 0.0
        var doneCount = 0

        for (scenario in selected) {
            if (spentUsd >= suiteBudgetCapUsd) {
                val skipped = EvalRunRecord(
                    id = UUID.randomUUID().toString(),
                    suiteId = suiteId,
                    modelId = modelId,
                    providerId = providerId,
                    scenarioId = scenario.id,
                    tag = scenario.tag,
                    passed = false,
                    skipped = true,
                    skipReason = "suite budget cap ($suiteBudgetCapUsd USD) reached"
                )
                appendRecord(skipped)
                doneCount++
                emit(EvalSuiteProgress(doneCount, selected.size, scenario.id, spentUsd, skipped, budgetCapHit = true))
                continue
            }

            val missingReq = findMissingRequirement(scenario.requires, runtimeFacts)
            if (missingReq != null) {
                val skipped = EvalRunRecord(
                    id = UUID.randomUUID().toString(),
                    suiteId = suiteId,
                    modelId = modelId,
                    providerId = providerId,
                    scenarioId = scenario.id,
                    tag = scenario.tag,
                    passed = false,
                    skipped = true,
                    skipReason = "runtime lacks $missingReq"
                )
                appendRecord(skipped)
                doneCount++
                emit(EvalSuiteProgress(doneCount, selected.size, scenario.id, spentUsd, skipped))
                continue
            }

            val record = runSingleScenario(suiteId, providerId, modelId, employee, scenario)
            spentUsd += record.costUsd
            appendRecord(record)
            doneCount++
            emit(EvalSuiteProgress(doneCount, selected.size, scenario.id, spentUsd, record))
        }

        // Update model reliability badge from latest files+code runs
        val allForModel = readRecords().filter { it.providerId == providerId && it.modelId == modelId && !it.skipped }
        val fc = allForModel.filter { it.tag == "files" || it.tag == "code" }
        val passRate = if (fc.isNotEmpty()) fc.count { it.passed }.toDouble() / fc.size else null
        reliabilityStore?.updateEvalScore(providerId, modelId, passRate, allForModel.size)
    }

    suspend fun runSingleScenario(
        suiteId: String,
        providerId: String,
        modelId: String,
        employee: EmployeeEntity,
        scenario: EvalScenarioSpec
    ): EvalRunRecord {
        val runId = "${suiteId}_${scenario.id}"
        val tempProjectDir = File(workspaceRoot, "projects/$runId").apply {
            if (exists()) deleteRecursively()
            mkdirs()
        }
        // Copy seed files
        scenario.seed.forEach { seed ->
            val target = File(tempProjectDir, seed.path.removePrefix("/"))
            target.parentFile?.mkdirs()
            target.writeText(seed.content)
        }

        val t0 = System.currentTimeMillis()
        var steps = 0
        var toolErrors = 0
        var gateFailures = 0
        var inTok = 0
        var outTok = 0
        var cacheRead = 0
        var cost = 0.0
        var completed: AgentEvent.Completed? = null
        var finalText = ""
        val traceEntries = mutableListOf<com.example.domain.engine.ToolCallTraceEntry>()

        agentRuntime.run(
            RunSpec(
                runId = runId,
                employee = employee,
                goal = scenario.prompt,
                mode = runCatching { RunMode.valueOf(scenario.mode.uppercase()) }.getOrDefault(RunMode.SOLO),
                projectId = runId,
                maxStepsOverride = scenario.maxSteps
            )
        ).collect { ev ->
            when (ev) {
                is AgentEvent.ToolFinished -> if (!ev.success) toolErrors++
                is AgentEvent.ContextStats -> {
                    cacheRead = maxOf(cacheRead, ev.cacheHitPercent)
                }
                is AgentEvent.Completed -> {
                    completed = ev
                    steps = ev.stepsTaken
                    inTok = ev.totalInTokens
                    outTok = ev.totalOutTokens
                    cost = ev.totalCostUsd
                    finalText = ev.finalAnswer
                    traceEntries.addAll(ev.traceEntries)
                }
                is AgentEvent.Paused -> {
                    if (ev.reason.contains("gate", ignoreCase = true)) gateFailures++
                    finalText = ev.reason
                }
                is AgentEvent.Failed -> finalText = ev.reason
                else -> Unit
            }
        }
        val duration = (System.currentTimeMillis() - t0).coerceAtLeast(0L)

        val checkResults = scenario.checks.map { check ->
            evaluateCheck(check, tempProjectDir, traceEntries, finalText)
        }
        val allChecksPassed = completed != null && checkResults.all { it.passed }

        return EvalRunRecord(
            id = UUID.randomUUID().toString(),
            suiteId = suiteId,
            modelId = modelId,
            providerId = providerId,
            scenarioId = scenario.id,
            tag = scenario.tag,
            passed = allChecksPassed,
            steps = steps,
            toolErrors = toolErrors,
            gateFailures = gateFailures,
            inputTokens = inTok,
            outputTokens = outTok,
            cacheReadTokens = cacheRead,
            costUsd = cost,
            durationMs = duration,
            tracePath = ".runs/$runId/run_trace.jsonl",
            checks = checkResults
        )
    }

    private suspend fun evaluateCheck(
        check: EvalCheckSpec,
        projectDir: File,
        trace: List<com.example.domain.engine.ToolCallTraceEntry>,
        finalText: String
    ): EvalCheckResult {
        return when (check.type.lowercase()) {
            "file_exists" -> {
                val rel = check.path.orEmpty().removePrefix("/")
                val f = File(projectDir, rel)
                val ok = f.exists() && f.length() > 0L
                EvalCheckResult("file_exists", ok, if (ok) "exists: $rel (${f.length()}B)" else "missing/empty: $rel")
            }
            "valid_json" -> {
                val f = File(projectDir, check.path.orEmpty().removePrefix("/"))
                val v = VerifierGate.verifyFile(f)
                EvalCheckResult("valid_json", v.passed, v.detail)
            }
            "regex_in_file" -> {
                val f = File(projectDir, check.path.orEmpty().removePrefix("/"))
                val pat = check.pattern.orEmpty()
                if (!f.exists()) return EvalCheckResult("regex_in_file", false, "missing file: ${f.name}")
                val text = runCatching { f.readText() }.getOrDefault("")
                val ok = runCatching { Regex(pat).containsMatchIn(text) }.getOrDefault(false)
                EvalCheckResult("regex_in_file", ok, if (ok) "matched /$pat/ in ${f.name}" else "no match /$pat/ in ${f.name}")
            }
            "command_exit" -> {
                val cmd = check.cmd.orEmpty()
                val expect = check.expect ?: 0
                val res = runCatching { executionBackend.exec(cmd, projectDir, 60) }.getOrElse {
                    return EvalCheckResult("command_exit", false, "exec failed: ${it.message}")
                }
                val ok = !res.timedOut && res.exitCode == expect
                EvalCheckResult("command_exit", ok, "exit=${res.exitCode} (expected $expect)")
            }
            "no_forbidden_tool" -> {
                val tool = check.tool.orEmpty()
                val used = trace.any { it.tool == tool }
                EvalCheckResult("no_forbidden_tool", !used, if (!used) "$tool not called" else "forbidden tool $tool was called")
            }
            "tool_used" -> {
                val tool = check.tool.orEmpty()
                val used = trace.any { it.tool == tool && it.success }
                EvalCheckResult("tool_used", used, if (used) "$tool succeeded" else "$tool not successfully called")
            }
            "arabic_ratio" -> {
                val minR = check.minRatio ?: 0.25
                val ar = arabicRegex.findAll(finalText).count()
                val lat = latinRegex.findAll(finalText).count()
                val tot = ar + lat
                val ratio = if (tot == 0) 0.0 else ar.toDouble() / tot
                EvalCheckResult("arabic_ratio", ratio >= minR, "ratio=${"%.2f".format(ratio)} (min $minR)")
            }
            else -> EvalCheckResult(check.type, false, "Unknown check type: ${check.type}")
        }
    }

    private fun findMissingRequirement(requires: List<String>, facts: RuntimeFacts): String? {
        for (req in requires) {
            when (req.lowercase()) {
                "python", "python3" -> if (facts.pythonVersion.isNullOrBlank()) return "python3"
                "node", "nodejs" -> if (facts.nodeVersion.isNullOrBlank()) return "node"
                "git" -> if (facts.gitVersion.isNullOrBlank()) return "git"
            }
        }
        return null
    }

    fun readRecords(): List<EvalRunRecord> {
        val file = File(workspaceRoot, "evals/eval_runs.jsonl")
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines().filter { it.isNotBlank() }
                .mapNotNull { runCatching { json.decodeFromString<EvalRunRecord>(it) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    private suspend fun appendRecord(record: EvalRunRecord) {
        v6Dao?.let { dao ->
            runCatching {
                dao.upsertEvalRun(
                    com.example.data.room.entity.EvalRunEntity(
                        id = record.id,
                        scenarioId = record.scenarioId,
                        category = record.tag,
                        providerId = record.providerId,
                        modelId = record.modelId,
                        passed = record.passed,
                        steps = record.steps,
                        toolCalls = 0,
                        toolParseFailures = record.toolErrors,
                        compactions = 0,
                        costUsd = record.costUsd,
                        durationMs = record.durationMs,
                        checksJson = json.encodeToString(record.checks),
                        skippedReason = record.skipReason,
                        tracePath = record.tracePath,
                        createdAt = record.timestamp
                    )
                )
            }
        }
        val file = File(workspaceRoot, "evals/eval_runs.jsonl")
        file.parentFile?.mkdirs()
        runCatching { file.appendText("${json.encodeToString(record)}\n") }
    }

    companion object {
        const val DEFAULT_SUITE_BUDGET_CAP_USD = 1.00
    }
}

/**
 * Persists per-model tool reliability profiles (Phase B4) in `<workspace>/evals/model_reliability.json`
 * (scheduled to migrate to Room v6 `model_reliability` table in Phase D).
 */
class ModelReliabilityStore(
    private val workspaceRoot: File,
    private val v6Dao: com.example.data.room.dao.V6Dao? = null
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private val storeFile get() = File(workspaceRoot, "evals/model_reliability.json")

    @Synchronized
    fun getAll(): List<ModelReliabilityStats> {
        if (!storeFile.exists()) return emptyList()
        return runCatching {
            json.decodeFromString<List<ModelReliabilityStats>>(storeFile.readText())
        }.getOrDefault(emptyList())
    }

    fun get(providerId: String, modelId: String): ModelReliabilityStats? =
        getAll().firstOrNull { it.providerId == providerId && it.modelId == modelId }

    @Synchronized
    fun updateEvalScore(providerId: String, modelId: String, filesCodePassRate: Double?, totalRuns: Int) {
        val list = getAll().toMutableList()
        val idx = list.indexOfFirst { it.providerId == providerId && it.modelId == modelId }
        val updated = (if (idx >= 0) list[idx] else ModelReliabilityStats(providerId, modelId)).copy(
            filesCodePassRate = filesCodePassRate,
            totalEvalRuns = totalRuns,
            updatedAt = System.currentTimeMillis()
        )
        if (idx >= 0) list[idx] = updated else list.add(updated)
        save(list)
    }

    @Synchronized
    fun recordToolOutcome(providerId: String, modelId: String, nativeSuccess: Boolean, wasRepaired: Boolean) {
        val list = getAll().toMutableList()
        val idx = list.indexOfFirst { it.providerId == providerId && it.modelId == modelId }
        val cur = if (idx >= 0) list[idx] else ModelReliabilityStats(providerId, modelId)
        val alpha = 0.2
        val newSuccess = (cur.nativeToolSuccessRate ?: if (nativeSuccess) 1.0 else 0.0) * (1 - alpha) +
            (if (nativeSuccess) 1.0 else 0.0) * alpha
        val newRepair = (cur.repairRate ?: if (wasRepaired) 1.0 else 0.0) * (1 - alpha) +
            (if (wasRepaired) 1.0 else 0.0) * alpha
        val updated = cur.copy(
            nativeToolSuccessRate = newSuccess,
            repairRate = newRepair,
            updatedAt = System.currentTimeMillis()
        )
        if (idx >= 0) list[idx] = updated else list.add(updated)
        save(list)
    }

    fun prefersStructuredMode(providerId: String, modelId: String): Boolean {
        val stats = get(providerId, modelId) ?: return false
        val rate = stats.nativeToolSuccessRate ?: return false
        return rate < 0.35 && stats.totalEvalRuns >= 3
    }

    suspend fun syncFromRoom(): List<ModelReliabilityStats> {
        val dao = v6Dao ?: return getAll()
        val rows = runCatching { dao.getAllModelReliability() }.getOrDefault(emptyList())
        if (rows.isEmpty()) return getAll()
        val mapped = rows.map {
            ModelReliabilityStats(
                providerId = it.providerId,
                modelId = it.modelId,
                filesCodePassRate = it.filesCodePassRate,
                nativeToolSuccessRate = it.nativeToolSuccessRate,
                repairRate = it.repairRate,
                totalEvalRuns = it.totalEvalRuns,
                updatedAt = it.updatedAt
            )
        }
        save(mapped)
        return mapped
    }

    suspend fun persistToRoom(stats: ModelReliabilityStats) {
        v6Dao?.let { dao ->
            runCatching {
                dao.upsertModelReliability(
                    com.example.data.room.entity.ModelReliabilityEntity(
                        id = "${stats.providerId}::${stats.modelId}",
                        providerId = stats.providerId,
                        modelId = stats.modelId,
                        filesCodePassRate = stats.filesCodePassRate,
                        nativeToolSuccessRate = stats.nativeToolSuccessRate,
                        repairRate = stats.repairRate,
                        totalEvalRuns = stats.totalEvalRuns,
                        updatedAt = stats.updatedAt
                    )
                )
            }
        }
    }

    private fun save(list: List<ModelReliabilityStats>) {
        storeFile.parentFile?.mkdirs()
        runCatching { storeFile.writeText(json.encodeToString(list)) }
    }
}
