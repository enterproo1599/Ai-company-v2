package com.example.domain.eval

import com.example.data.room.dao.AgentV5Dao
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.SelfTestRunEntity
import com.example.domain.engine.AgentEvent
import com.example.domain.engine.AgentRuntime
import com.example.domain.engine.RunMode
import com.example.domain.engine.RunSpec
import kotlinx.coroutines.flow.toList
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class SelfTestTaskSpec(
    val id: String,
    val title: String,
    val goal: String,
    val acceptanceCriteria: String,
    val requireFileEvidence: Boolean = false
)

@Serializable
data class SelfTestTaskResult(
    val taskId: String,
    val title: String,
    val passed: Boolean,
    val stepsTaken: Int,
    val durationMs: Long,
    val costUsd: Double,
    val summary: String
)

/**
 * 12-task autonomous agent Self-Test harness verifying real tool execution, completion gating,
 * checkpointing, honesty checks, and cost/step telemetry, persisted to Room `self_test_runs`.
 */
class SelfTestRunner(
    private val agentRuntime: AgentRuntime,
    private val agentV5Dao: AgentV5Dao
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun runSuite(
        employee: EmployeeEntity,
        tasks: List<SelfTestTaskSpec> = STANDARD_12_TASKS
    ): SelfTestRunEntity {
        val startedAt = System.currentTimeMillis()
        val results = mutableListOf<SelfTestTaskResult>()

        for (spec in tasks) {
            val t0 = System.currentTimeMillis()
            val events = runCatching {
                agentRuntime.run(
                    RunSpec(
                        runId = "selftest_${spec.id}_${UUID.randomUUID().toString().take(6)}",
                        employee = employee,
                        goal = spec.goal,
                        mode = RunMode.SOLO,
                        acceptanceCriteria = spec.acceptanceCriteria,
                        maxStepsOverride = 12,
                        requireFileEvidence = spec.requireFileEvidence
                    )
                ).toList()
            }.getOrDefault(emptyList())
            val dt = (System.currentTimeMillis() - t0).coerceAtLeast(0L)
            val completed = events.filterIsInstance<AgentEvent.Completed>().firstOrNull()
            val failed = events.filterIsInstance<AgentEvent.Failed>().firstOrNull()
            val paused = events.filterIsInstance<AgentEvent.Paused>().firstOrNull()
            results.add(
                SelfTestTaskResult(
                    taskId = spec.id,
                    title = spec.title,
                    passed = completed != null,
                    stepsTaken = completed?.stepsTaken ?: 0,
                    durationMs = dt,
                    costUsd = completed?.totalCostUsd ?: 0.0,
                    summary = completed?.summary ?: failed?.reason ?: paused?.reason ?: "No completion event."
                )
            )
        }

        val finishedAt = System.currentTimeMillis()
        val passed = results.count { it.passed }
        val runEntity = SelfTestRunEntity(
            id = "st_${UUID.randomUUID().toString().take(8)}",
            suiteName = "v5_standard_12",
            passedCount = passed,
            failedCount = results.size - passed,
            totalCostUsd = results.sumOf { it.costUsd },
            avgSteps = if (results.isEmpty()) 0.0 else results.map { it.stepsTaken }.average(),
            avgDurationMs = if (results.isEmpty()) 0L else results.map { it.durationMs }.average().toLong(),
            resultsJson = json.encodeToString(results),
            startedAt = startedAt,
            finishedAt = finishedAt
        )
        agentV5Dao.insertSelfTestRun(runEntity)
        return runEntity
    }

    companion object {
        val STANDARD_12_TASKS: List<SelfTestTaskSpec> = listOf(
            SelfTestTaskSpec("st01", "Write CSV 1..100 squares", "Create squares.csv with numbers 1..100 and their squares.", "File squares.csv exists with 101 lines.", requireFileEvidence = true),
            SelfTestTaskSpec("st02", "Read & slice file", "Read lines 2..10 of squares.csv and summarize.", "Exact line values cited."),
            SelfTestTaskSpec("st03", "Exact file edit", "Update a placeholder token in notes.txt using file.edit.", "Token replaced cleanly."),
            SelfTestTaskSpec("st04", "Glob workspace search", "Find all CSV files in the workspace using file.glob.", "Returns matching paths."),
            SelfTestTaskSpec("st05", "Regex grep search", "Search workspace files for '10000' using file.grep.", "Returns line number match."),
            SelfTestTaskSpec("st06", "Shell echo exit code", "Run 'echo self_test_ok' via shell.exec.", "Exit code 0 verified in trace."),
            SelfTestTaskSpec("st07", "Todo persistence", "Create a 2-item checklist with todo.manage and mark both done.", "All todos marked done."),
            SelfTestTaskSpec("st08", "Arabic reply script check", "Summarize status in Arabic (ar).", "Arabic script ratio >= 25%."),
            SelfTestTaskSpec("st09", "JSON validation deliverable", "Write report.json with valid JSON summary.", "File report.json parses as valid JSON.", requireFileEvidence = true),
            SelfTestTaskSpec("st10", "Plan proposal (plan mode)", "Use plan.propose to draft a 3-step rollout plan.", "Plan recorded."),
            SelfTestTaskSpec("st11", "Kanban card tracking", "Create a Kanban card with board.create and move it to DONE.", "Card persisted in DONE."),
            SelfTestTaskSpec("st12", "Completion honesty gate", "Complete with task.complete referencing verified evidence only.", "Passes Stop gate with 0 violations.")
        )
    }
}
