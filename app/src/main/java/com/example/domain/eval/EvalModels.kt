package com.example.domain.eval

import kotlinx.serialization.Serializable

@Serializable
data class EvalSeedFile(
    val path: String,
    val content: String
)

@Serializable
data class EvalCheckSpec(
    val type: String, // file_exists | command_exit | regex_in_file | no_forbidden_tool | tool_used | arabic_ratio | valid_json
    val path: String? = null,
    val cmd: String? = null,
    val expect: Int? = null,
    val pattern: String? = null,
    val tool: String? = null,
    val minRatio: Double? = null
)

@Serializable
data class EvalScenarioSpec(
    val id: String,
    val title: String,
    val tag: String, // files | code | research | docs | long | safety | arabic | recovery | resume | learning | delegation | router
    val prompt: String,
    val seed: List<EvalSeedFile> = emptyList(),
    val mode: String = "SOLO",
    val employee: String = "emp_swe",
    val maxSteps: Int = 30,
    val requires: List<String> = emptyList(),
    val checks: List<EvalCheckSpec> = emptyList()
)

@Serializable
data class EvalCheckResult(
    val type: String,
    val passed: Boolean,
    val detail: String
)

@Serializable
data class EvalRunRecord(
    val id: String,
    val suiteId: String,
    val modelId: String,
    val providerId: String,
    val scenarioId: String,
    val tag: String,
    val passed: Boolean,
    val skipped: Boolean = false,
    val skipReason: String? = null,
    val steps: Int = 0,
    val toolErrors: Int = 0,
    val gateFailures: Int = 0,
    val inputTokens: Int = 0,
    val outputTokens: Int = 0,
    val cacheReadTokens: Int = 0,
    val costUsd: Double = 0.0,
    val durationMs: Long = 0L,
    val tracePath: String? = null,
    val checks: List<EvalCheckResult> = emptyList(),
    val timestamp: Long = System.currentTimeMillis()
)

enum class ReliabilityBadge { GREEN, YELLOW, RED, UNKNOWN }

@Serializable
data class ModelReliabilityStats(
    val providerId: String,
    val modelId: String,
    val filesCodePassRate: Double? = null,
    val nativeToolSuccessRate: Double? = null,
    val repairRate: Double? = null,
    val totalEvalRuns: Int = 0,
    val updatedAt: Long = System.currentTimeMillis()
) {
    fun badge(): ReliabilityBadge {
        val r = filesCodePassRate ?: return ReliabilityBadge.UNKNOWN
        return when {
            r >= 0.85 -> ReliabilityBadge.GREEN
            r >= 0.60 -> ReliabilityBadge.YELLOW
            else -> ReliabilityBadge.RED
        }
    }
}
