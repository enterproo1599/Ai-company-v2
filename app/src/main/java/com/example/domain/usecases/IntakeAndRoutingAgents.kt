package com.example.domain.usecases

import com.example.data.room.dao.OrganizationDao
import com.example.domain.engine.PromptAssembler
import com.example.domain.engine.PromptAssemblyRequest
import com.example.domain.models.CeoIntakeResult
import com.example.domain.models.ChatMessage
import com.example.domain.models.CooRoutingResult
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import com.example.domain.models.StreamEvent
import com.example.domain.models.ToolSpec
import com.example.domain.repository.ProviderRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.json.Json
import java.util.UUID

class CeoIntakeAgent(
    private val organizationDao: OrganizationDao,
    private val providerRepository: ProviderRepository,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun processIntake(
        chairmanRequest: String,
        answers: Map<Int, String> = emptyMap(),
        companyHandbook: String
    ): Result<CeoIntakeResult> = runCatching {
        val ceo = organizationDao.getEmployee("emp_ceo")
            ?: throw IllegalStateException("CEO specialist not seeded")
        val routes = modelResolver.resolveForEmployee(ceo.id)
        require(routes.primary != null || routes.fallback != null) {
            "Configure and enable an LLM provider/model in Settings first."
        }

        val answeredPrompt = buildString {
            appendLine("Chairman Raw Request:")
            appendLine(chairmanRequest)
            if (answers.isNotEmpty()) {
                appendLine()
                appendLine("Chairman Clarification Answers:")
                answers.forEach { (qNum, ans) ->
                    appendLine("Q$qNum Answer: $ans")
                }
            }
            appendLine()
            appendLine("Produce a JSON object matching this schema:")
            appendLine("""
                {
                  "isReady": boolean,
                  "brief": {
                    "title": string,
                    "objective": string,
                    "scopeIn": [string],
                    "scopeOut": [string],
                    "deliverables": [string],
                    "successCriteria": [string],
                    "assumptions": [string],
                    "estimatedBudgetUsd": number
                  } or null,
                  "questions": [
                    {
                      "questionNumber": number (1 to 3 max),
                      "question": string,
                      "rationale": string
                    }
                  ],
                  "externalBlockers": [string]
                }
            """.trimIndent())
            appendLine(
                "Autonomous Intake Policy: NEVER stall on routine ambiguity (audience, tone, format, timeframe, metrics). " +
                    "Pick sensible, industry-standard defaults, document them clearly in brief.assumptions, set isReady = true, questions = [], externalBlockers = [], and populate the full ProjectBrief. " +
                    "ONLY set isReady = false and populate externalBlockers when a true external blocker prevents starting (missing/unreadable required file, denied permissions, or missing credentials). " +
                    "Output ONLY valid JSON."
            )
        }

        val assembled = PromptAssembler.assemble(
            PromptAssemblyRequest(
                companyHandbook = companyHandbook,
                employee = ceo,
                currentTaskAndCriteria = answeredPrompt,
                allowedTools = emptyList(),
                includeOutputTemplate = false,
                useStructuredToolFallback = false
            )
        )

        val req = LlmRequest(
            model = routes.primary?.modelId ?: routes.fallback!!.modelId,
            messages = listOf(ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(assembled.systemPrompt)))) +
                assembled.retainedHistory +
                listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("Analyze intake and output JSON:")))),
            temperature = 0.2
        )

        val rawText = StringBuilder()
        fallbackExecutor.execute(
            routes = routes,
            requestFactory = { req }
        ).collect { event ->
            if (event is StreamEvent.TextDelta) rawText.append(event.text)
        }

        val cleanJson = extractJsonBlock(rawText.toString())
        json.decodeFromString<CeoIntakeResult>(cleanJson)
    }

    private fun extractJsonBlock(raw: String): String {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        return if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
    }
}

class CooRoutingAgent(
    private val organizationDao: OrganizationDao,
    private val providerRepository: ProviderRepository,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun routeBrief(
        briefSummary: String,
        companyHandbook: String
    ): Result<CooRoutingResult> = runCatching {
        val coo = organizationDao.getEmployee("emp_coo")
            ?: throw IllegalStateException("COO specialist not seeded")
        val depts = organizationDao.observeDepartments().first()
        val employees = organizationDao.observeEmployees().first()

        val routes = modelResolver.resolveForEmployee(coo.id)
        require(routes.primary != null || routes.fallback != null) {
            "Configure and enable an LLM provider/model in Settings first."
        }

        val activeRosterSummary = depts.map { dept ->
            val deptEmps = employees.filter { it.departmentId == dept.id && it.status == com.example.domain.models.EmployeeStatus.ACTIVE }
            "- ${dept.name} (${dept.id}): ${dept.charter}. Active Specialists: ${deptEmps.map { "${it.name} (${it.title})" }.joinToString(", ")}"
        }.joinToString("\n")

        val routingPrompt = buildString {
            appendLine("Project Brief Summary:")
            appendLine(briefSummary)
            appendLine()
            appendLine("Available Departments & Active Specialists:")
            appendLine(activeRosterSummary)
            appendLine()
            appendLine("Route this project across primary and supporting active departments by returning a JSON object matching this schema:")
            appendLine("""
                {
                  "primaryDepartments": [
                    {
                      "departmentId": string,
                      "departmentName": string,
                      "rationale": string,
                      "assignedSpecialists": [string]
                    }
                  ],
                  "supportingDepartments": [
                    {
                      "departmentId": string,
                      "departmentName": string,
                      "rationale": string,
                      "assignedSpecialists": [string]
                    }
                  ],
                  "executiveSummary": string
                }
            """.trimIndent())
            appendLine("Output ONLY valid JSON.")
        }

        val assembled = PromptAssembler.assemble(
            PromptAssemblyRequest(
                companyHandbook = companyHandbook,
                employee = coo,
                currentTaskAndCriteria = routingPrompt,
                allowedTools = emptyList(),
                includeOutputTemplate = false
            )
        )

        val req = LlmRequest(
            model = routes.primary?.modelId ?: routes.fallback!!.modelId,
            messages = listOf(ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(assembled.systemPrompt)))) +
                assembled.retainedHistory +
                listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("Route brief and output JSON:")))),
            temperature = 0.2
        )

        val rawText = StringBuilder()
        fallbackExecutor.execute(
            routes = routes,
            requestFactory = { req }
        ).collect { event ->
            if (event is StreamEvent.TextDelta) rawText.append(event.text)
        }

        val cleanJson = extractJsonBlock(rawText.toString())
        json.decodeFromString<CooRoutingResult>(cleanJson)
    }

    private fun extractJsonBlock(raw: String): String {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        return if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
    }
}
