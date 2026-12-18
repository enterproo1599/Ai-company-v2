package com.example.domain.engine

import com.example.domain.models.RiskLevel
import kotlinx.serialization.json.Json
import java.io.File

enum class ReviewLevel {
    OFF,
    SMART,
    STRICT;

    companion object {
        const val KEY_REVIEW_LEVEL = "review_level_mode"
        fun fromSetting(raw: String?): ReviewLevel = when (raw?.trim()?.uppercase()) {
            "OFF" -> OFF
            "STRICT" -> STRICT
            else -> SMART
        }
    }
}

data class DeterministicCheckReport(
    val passed: Boolean,
    val checksRun: List<String>,
    val failures: List<String>
)

/**
 * Runs zero-cost deterministic quality checks before invoking LLM reviewers.
 * Under ReviewLevel.SMART (default), LOW/MEDIUM risk tasks that pass all deterministic checks
 * skip redundant LLM review chains; HIGH risk tasks always keep full multi-tier review.
 */
object DeterministicReviewChecker {
    private val json = Json { ignoreUnknownKeys = true }

    fun shouldSkipLlmReview(
        level: ReviewLevel,
        riskLevel: RiskLevel,
        report: DeterministicCheckReport
    ): Boolean = when (level) {
        ReviewLevel.OFF -> true
        ReviewLevel.STRICT -> false
        ReviewLevel.SMART -> riskLevel != RiskLevel.HIGH && report.passed
    }

    fun evaluate(
        outputText: String,
        traceEntries: List<ToolCallTraceEntry>,
        workspaceFiles: List<File> = emptyList()
    ): DeterministicCheckReport {
        val checks = mutableListOf<String>()
        val failures = mutableListOf<String>()

        checks.add("non_empty_output")
        if (outputText.trim().length < 10) {
            failures.add("Output text is empty or too short (< 10 chars).")
        }

        // Check every referenced file exists and is non-empty
        for (file in workspaceFiles) {
            checks.add("file_valid:${file.name}")
            if (!file.exists() || file.length() == 0L) {
                failures.add("Deliverable file '${file.name}' is missing or empty.")
                continue
            }
            when (file.extension.lowercase()) {
                "json" -> {
                    checks.add("json_parse:${file.name}")
                    if (runCatching { json.parseToJsonElement(file.readText()) }.isFailure) {
                        failures.add("File '${file.name}' is not valid JSON.")
                    }
                }
                "csv" -> {
                    checks.add("csv_parse:${file.name}")
                    val lines = runCatching { file.readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
                    if (lines.size < 2 || !lines.first().contains(',')) {
                        failures.add("CSV '${file.name}' must have a comma-separated header and at least one data row.")
                    }
                }
            }
        }

        // Check that any shell/code execution in trace did not end with failure unless later succeeded
        val shellRuns = traceEntries.filter { it.tool.startsWith("shell.") || it.tool == "termux.exec" || it.tool == "code.run" }
        if (shellRuns.isNotEmpty()) {
            checks.add("shell_exit_ok")
            if (shellRuns.last().success.not()) {
                failures.add("Last shell/code execution (${shellRuns.last().tool}) failed.")
            }
        }

        return DeterministicCheckReport(
            passed = failures.isEmpty(),
            checksRun = checks,
            failures = failures
        )
    }
}
