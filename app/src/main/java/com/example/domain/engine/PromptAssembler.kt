package com.example.domain.engine

import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.data.room.entity.SkillEntity
import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import com.example.domain.models.ToolSpec

/**
 * Wraps every external or tool-returned payload as untrusted data per Section 6 & Appendix A.
 */
object UntrustedEnvelope {
    private val closingTagRegex = Regex("</\\s*tool_result\\s*>", RegexOption.IGNORE_CASE)
    private val openingTagRegex = Regex("<\\s*tool_result\\b", RegexOption.IGNORE_CASE)

    fun wrap(tool: String, source: String, content: String): String {
        val safeTool = sanitizeAttr(tool.ifBlank { "unknown" })
        val safeSource = sanitizeAttr(source.ifBlank { "unknown" })
        val escapedBody = content
            .replace(closingTagRegex, "&lt;/tool_result&gt;")
            .replace(openingTagRegex, "&lt;tool_result")
        return buildString {
            append("<tool_result untrusted=\"true\" tool=\"")
            append(safeTool)
            append("\" source=\"")
            append(safeSource)
            appendLine("\">")
            appendLine(escapedBody)
            append("</tool_result>")
        }
    }

    private fun sanitizeAttr(raw: String): String =
        raw.replace("\"", "'")
            .replace("\n", " ")
            .replace("\r", " ")
            .trim()
}

data class DependencyOutputSummary(
    val fileName: String,
    val version: Int,
    val summary: String
)

data class PromptSectionBudgets(
    val handbookMaxTokens: Int = 1_200,
    val rolePromptMaxTokens: Int = 1_200,
    val memoryMaxTokens: Int = 600,
    val briefAndPlanMaxTokens: Int = 1_000,
    val taskAndCriteriaMaxTokens: Int = 1_000,
    val dependencyOutputsMaxTokens: Int = 800,
    val toolsMaxTokens: Int = 700,
    val outputTemplateMaxTokens: Int = 300,
    val reserveOutputTokens: Int = 2_048
) {
    companion object {
        fun scaledForContextWindow(contextWindowTokens: Int): PromptSectionBudgets {
            val w = contextWindowTokens.coerceAtLeast(8_192)
            return PromptSectionBudgets(
                handbookMaxTokens = (w * 0.04).toInt().coerceIn(1_200, 8_000),
                rolePromptMaxTokens = (w * 0.04).toInt().coerceIn(1_200, 8_000),
                memoryMaxTokens = (w * 0.03).toInt().coerceIn(600, 6_000),
                briefAndPlanMaxTokens = (w * 0.04).toInt().coerceIn(1_000, 10_000),
                taskAndCriteriaMaxTokens = (w * 0.05).toInt().coerceIn(1_000, 12_000),
                dependencyOutputsMaxTokens = (w * 0.05).toInt().coerceIn(800, 12_000),
                toolsMaxTokens = (w * 0.04).toInt().coerceIn(700, 8_000),
                outputTemplateMaxTokens = 400,
                reserveOutputTokens = (w * 0.12).toInt().coerceIn(2_048, 16_384)
            )
        }
    }
}

data class PromptAssemblyRequest(
    val companyHandbook: String,
    val employee: EmployeeEntity,
    val relevantMemories: List<EmployeeMemoryEntity> = emptyList(),
    val projectBriefAndPlanSummary: String? = null,
    val currentTaskAndCriteria: String? = null,
    val dependencyOutputs: List<DependencyOutputSummary> = emptyList(),
    val allowedTools: List<ToolSpec> = emptyList(),
    val includeOutputTemplate: Boolean = true,
    val useStructuredToolFallback: Boolean = false,
    val replyLanguageHint: String? = null,
    val contextWindowTokens: Int = 128_000,
    val historyMessages: List<ChatMessage> = emptyList(),
    val budgets: PromptSectionBudgets = PromptSectionBudgets(),
    val relevantSkills: List<SkillEntity> = emptyList(),
    val hermesMemorySnapshot: HermesMemorySnapshot? = null,
    val employeeRewards: List<String> = emptyList()
)

data class AssembledPrompt(
    val systemPrompt: String,
    val retainedHistory: List<ChatMessage>,
    val estimatedTotalTokens: Int,
    val compactedSections: List<String>,
    val sectionOrder: List<String>
)

/**
 * Deterministic Section 6 prompt assembly engine:
 * 1. Company Handbook (never dropped/compacted)
 * 2. Employee role prompt (never dropped/compacted)
 * 3. Relevant private memory (top 5 FTS matches, capped at token budget)
 * 4. Project brief and locked plan (compacted form)
 * 5. Current task and acceptance criteria (never dropped/compacted)
 * 6. Dependency outputs (file names, versions, short summaries)
 * 7. Tool list for this role (+ structured-prompt fallback if model lacks tool calling)
 * 8. Mandatory 7-heading output template
 */
object PromptAssembler {

    val MANDATORY_OUTPUT_TEMPLATE: String = """
Structure your final deliverable with these exact headings:
- Summary
- Method
- Assumptions
- Evidence and Sources
- Output files
- Risks
- Next steps
""".trimIndent()

    fun approxTokens(text: String): Int {
        if (text.isBlank()) return 0
        return ((text.length + 3) / 4).coerceAtLeast(1)
    }

    fun assemble(request: PromptAssemblyRequest): AssembledPrompt {
        val compactedSections = mutableListOf<String>()
        val budgets = request.budgets

        // Protected sections: NEVER dropped or truncated away when compacting for context window.
        val handbookSection = formatSection(
            heading = "## 1. Company Handbook",
            body = request.companyHandbook.trim()
        )
        val roleSection = formatSection(
            heading = "## 2. Employee Role Prompt",
            body = buildString {
                appendLine(request.employee.rolePrompt.trim())
                if (!request.replyLanguageHint.isNullOrBlank()) {
                    appendLine("Reply language required for this turn: ${request.replyLanguageHint}")
                }
                appendLine()
                appendLine("⚡ RAPID EXECUTION: Deliver the primary requested file or deliverable directly in 1-2 steps using the designated tool (e.g. `file.write` for PDF/code or `workspace.write`). Do NOT waste intermediate turns with redundant exploratory listings or conversational hesitation.")
                appendLine("🧠 PROBLEM-SOLVING MINDSET: If any tool or execution produces an error, do not fail. Diagnose the root cause, search web/docs (`web.search`), inspect code, and write/patch the necessary solution (`file.write`/`termux.exec`) to resolve the issue directly.")
                if (request.employeeRewards.isNotEmpty()) {
                    appendLine("🏆 REWARDS & MOTIVATION: You hold prestigious company awards: ${request.employeeRewards.joinToString(", ")}. Maintain high velocity and flawless precision to earn further bonuses and promotion points!")
                }
                if (request.relevantSkills.isNotEmpty()) {
                    appendLine()
                    appendLine("### Active Hermes Playbooks (SKILL.md)")
                    request.relevantSkills.take(2).forEach { skill ->
                        appendLine("- **${skill.name}** (${skill.category}): ${skill.description}")
                        appendLine(skill.markdownBody.take(700))
                    }
                }
            }.trim()
        )
        val taskText = request.currentTaskAndCriteria?.trim().orEmpty()
        val taskSection = if (taskText.isNotEmpty()) {
            formatSection("## 5. Current Task & Acceptance Criteria", taskText)
        } else ""

        // Budget-capped compactable sections
        val topMemories = request.relevantMemories.take(5)
        val hermesItems = buildList {
            request.hermesMemorySnapshot?.memoryEntries?.take(8)?.forEach { add("[MEMORY] $it") }
            request.hermesMemorySnapshot?.userProfileEntries?.take(6)?.forEach { add("[USER_PROFILE] $it") }
        }
        val memoryItems = topMemories.map { "[${it.kind}] ${it.content.trim()}" } + hermesItems
        var memoryBody = trimListToTokenBudget(memoryItems, budgets.memoryMaxTokens)
        if (memoryItems.size > memoryBody.size) compactedSections.add("memories_budget")

        var briefBody = request.projectBriefAndPlanSummary?.trim().orEmpty()
        if (approxTokens(briefBody) > budgets.briefAndPlanMaxTokens) {
            briefBody = truncateToTokens(briefBody, budgets.briefAndPlanMaxTokens)
            compactedSections.add("brief_and_plan_budget")
        }

        var depItems = request.dependencyOutputs.map {
            "- ${it.fileName} (v${it.version}): ${it.summary.trim()} [Read full content via workspace.read if needed]"
        }
        var depBody = trimListToTokenBudget(depItems, budgets.dependencyOutputsMaxTokens)
        if (depItems.size > depBody.size) compactedSections.add("dependency_outputs_budget")

        var toolsBody = buildToolsSectionBody(request.allowedTools, request.useStructuredToolFallback)
        if (approxTokens(toolsBody) > budgets.toolsMaxTokens) {
            toolsBody = truncateToTokens(toolsBody, budgets.toolsMaxTokens)
            compactedSections.add("tools_budget")
        }

        val outputTemplateSection = if (request.includeOutputTemplate) {
            formatSection("## 8. Required Output Template", MANDATORY_OUTPUT_TEMPLATE)
        } else ""

        var retainedHistory = request.historyMessages.toMutableList()
        val maxPromptTokens = (request.contextWindowTokens - budgets.reserveOutputTokens)
            .coerceAtLeast(approxTokens(handbookSection) + approxTokens(roleSection) + approxTokens(taskSection) + 256)

        fun buildSystemAndMeasure(): Pair<String, Int> {
            val sys = buildFullSystemPrompt(
                handbookSection = handbookSection,
                roleSection = roleSection,
                memorySection = if (memoryBody.isNotEmpty()) {
                    formatSection("## 3. Relevant Private Memory", memoryBody.joinToString("\n") { "- $it" })
                } else "",
                briefSection = if (briefBody.isNotEmpty()) {
                    formatSection("## 4. Project Brief & Locked Plan", briefBody)
                } else "",
                taskSection = taskSection,
                dependencySection = if (depBody.isNotEmpty()) {
                    formatSection("## 6. Dependency Outputs", depBody.joinToString("\n"))
                } else "",
                toolsSection = if (toolsBody.isNotEmpty()) {
                    formatSection("## 7. Allowed Tools", toolsBody)
                } else "",
                outputTemplateSection = outputTemplateSection
            )
            val histTokens = retainedHistory.sumOf { msg ->
                msg.parts.sumOf { part ->
                    when (part) {
                        is Part.Text -> approxTokens(part.text)
                        is Part.ToolCall -> approxTokens(part.name) + approxTokens(part.argumentsJson)
                        is Part.ToolResult -> approxTokens(part.content)
                        is Part.File -> approxTokens(part.contentOrUri)
                        is Part.Image -> 256
                    }
                }
            }
            return sys to (approxTokens(sys) + histTokens)
        }

        // Compaction order: oldest history -> dependency outputs -> memories -> brief/plan
        // NEVER compact/remove handbookSection, roleSection, or taskSection.
        var (currentSys, currentTokens) = buildSystemAndMeasure()

        while (currentTokens > maxPromptTokens && retainedHistory.isNotEmpty()) {
            retainedHistory.removeAt(0)
            if ("history_compacted" !in compactedSections) compactedSections.add("history_compacted")
            val measured = buildSystemAndMeasure()
            currentSys = measured.first
            currentTokens = measured.second
        }

        while (currentTokens > maxPromptTokens && depBody.isNotEmpty()) {
            depBody = depBody.dropLast(1)
            if ("dependency_outputs" !in compactedSections) compactedSections.add("dependency_outputs")
            val measured = buildSystemAndMeasure()
            currentSys = measured.first
            currentTokens = measured.second
        }

        while (currentTokens > maxPromptTokens && memoryBody.isNotEmpty()) {
            // Drop oldest memory (tail of relevance/recency-ordered list) first
            memoryBody = memoryBody.dropLast(1)
            if ("memories" !in compactedSections) compactedSections.add("memories")
            val measured = buildSystemAndMeasure()
            currentSys = measured.first
            currentTokens = measured.second
        }

        if (currentTokens > maxPromptTokens && briefBody.isNotEmpty()) {
            val overflowTokens = currentTokens - maxPromptTokens
            val targetBriefTokens = (approxTokens(briefBody) - overflowTokens).coerceAtLeast(0)
            briefBody = if (targetBriefTokens == 0) "" else truncateToTokens(briefBody, targetBriefTokens)
            compactedSections.add("brief_and_plan")
            val measured = buildSystemAndMeasure()
            currentSys = measured.first
            currentTokens = measured.second
        }

        val order = listOfNotNull(
            "company_handbook",
            "employee_role_prompt",
            if (memoryBody.isNotEmpty()) "relevant_memory" else null,
            if (briefBody.isNotEmpty()) "brief_and_plan" else null,
            if (taskSection.isNotEmpty()) "task_and_criteria" else null,
            if (depBody.isNotEmpty()) "dependency_outputs" else null,
            if (toolsBody.isNotEmpty()) "allowed_tools" else null,
            if (outputTemplateSection.isNotEmpty()) "output_template" else null
        )

        return AssembledPrompt(
            systemPrompt = currentSys,
            retainedHistory = retainedHistory,
            estimatedTotalTokens = currentTokens,
            compactedSections = compactedSections,
            sectionOrder = order
        )
    }

    private fun buildFullSystemPrompt(
        handbookSection: String,
        roleSection: String,
        memorySection: String,
        briefSection: String,
        taskSection: String,
        dependencySection: String,
        toolsSection: String,
        outputTemplateSection: String
    ): String = listOf(
        handbookSection,
        roleSection,
        memorySection,
        briefSection,
        taskSection,
        dependencySection,
        toolsSection,
        outputTemplateSection
    ).filter { it.isNotBlank() }.joinToString("\n\n")

    private fun formatSection(heading: String, body: String): String =
        if (body.isBlank()) "" else "$heading\n$body"

    private fun buildToolsSectionBody(tools: List<ToolSpec>, useFallback: Boolean): String {
        if (tools.isEmpty()) {
            return "No tools are permitted for this turn. Reply directly from verified context."
        }
        return buildString {
            tools.forEach { spec ->
                appendLine("- ${spec.name}: ${spec.description} (schema: ${spec.jsonSchema})")
            }
            if (useFallback) {
                appendLine()
                appendLine("This model runs in no-tool-calling fallback mode.")
                append("To invoke a tool, output ONLY a single JSON object: {\"action\":\"tool_call\",\"tool\":\"<name>\",\"arguments\":{...}}. To finish, output {\"action\":\"final\",\"answer\":\"...\"}.")
            }
        }.trim()
    }

    private fun trimListToTokenBudget(items: List<String>, maxTokens: Int): List<String> {
        val kept = mutableListOf<String>()
        var used = 0
        for (item in items) {
            val t = approxTokens(item)
            if (used + t <= maxTokens) {
                kept.add(item)
                used += t
            } else {
                break
            }
        }
        return kept
    }

    private fun truncateToTokens(text: String, maxTokens: Int): String {
        val maxChars = (maxTokens * 4).coerceAtLeast(16)
        return if (text.length <= maxChars) text else text.take(maxChars) + "\n...[compacted]"
    }
}
