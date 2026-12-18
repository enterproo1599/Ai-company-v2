package com.example.domain.usecases

import com.example.data.room.dao.OrganizationDao
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.engine.PromptAssembler
import com.example.domain.engine.PromptAssemblyRequest
import com.example.domain.models.ChatMessage
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.ModelRoute
import com.example.domain.models.Part
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ResolvedEmployeeRoutes
import com.example.domain.models.StreamEvent
import com.example.domain.repository.ProviderRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class PmoPlanningAgent(
    private val organizationDao: OrganizationDao,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor,
    private val providerRepository: ProviderRepository? = null
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun generatePlan(
        brief: ProjectBrief,
        companyHandbook: String,
        budgetCapUsd: Double = brief.estimatedBudgetUsd
    ): Result<ProjectPlanDto> = runCatching {
        val pm = organizationDao.getEmployee("emp_pm")
            ?: throw IllegalStateException("Program Manager specialist not seeded")
        val allEmployees = organizationDao.observeEmployees().first()
        val activeEmployees = allEmployees.filter { it.status == EmployeeStatus.ACTIVE }

        val pmRoutes = modelResolver.resolveForEmployee(pm.id)
        require(pmRoutes.primary != null || pmRoutes.fallback != null) {
            "Configure and enable an LLM provider/model in Settings first."
        }

        val activeSpecialistList = activeEmployees.joinToString("\n") {
            "- ID: ${it.id} | Name: ${it.name} (${it.title}) | Dept: ${it.departmentId}"
        }

        val planningPrompt = buildPlanningPrompt(brief, budgetCapUsd, activeSpecialistList)
        val draftRaw = executeSingleTurn(
            employee = pm,
            companyHandbook = companyHandbook,
            promptContent = planningPrompt,
            userPrompt = "Generate plan DAG JSON:",
            routes = pmRoutes
        )
        val draftPlan = json.decodeFromString<ProjectPlanDto>(extractJsonBlock(draftRaw))

        val initialValidation = PlanValidator.validate(
            plan = draftPlan,
            brief = brief,
            allEmployees = allEmployees,
            budgetCapUsd = budgetCapUsd
        )

        val finalPlan: ProjectPlanDto
        val finalValidation: PlanValidationResult

        if (initialValidation.isValid) {
            finalPlan = draftPlan
            finalValidation = initialValidation
        } else {
            // Exactly 1 LLM auto-repair pass using Utility Model (or PM route if unset)
            val repairRoutes = resolveRepairRoutes(pmRoutes)
            val repairPrompt = buildRepairPrompt(
                brief = brief,
                activeSpecialistList = activeSpecialistList,
                draftPlan = draftPlan,
                errors = initialValidation.errors
            )
            val repairedRaw = executeSingleTurn(
                employee = pm,
                companyHandbook = companyHandbook,
                promptContent = repairPrompt,
                userPrompt = "Fix all validation errors and output ONLY valid repaired JSON:",
                routes = repairRoutes
            )
            val repairedPlan = json.decodeFromString<ProjectPlanDto>(extractJsonBlock(repairedRaw))
            val repairedValidation = PlanValidator.validate(
                plan = repairedPlan,
                brief = brief,
                allEmployees = allEmployees,
                budgetCapUsd = budgetCapUsd
            )
            if (!repairedValidation.isValid) {
                throw PlanValidationException(repairedValidation.errors)
            }
            finalPlan = repairedPlan
            finalValidation = repairedValidation
        }

        finalPlan.copy(
            totalEstimatedCostUsd = finalValidation.normalizedTotalCostUsd,
            budgetWarning = finalValidation.warnings.firstOrNull()
        )
    }

    private suspend fun executeSingleTurn(
        employee: EmployeeEntity,
        companyHandbook: String,
        promptContent: String,
        userPrompt: String,
        routes: ResolvedEmployeeRoutes
    ): String {
        val assembled = PromptAssembler.assemble(
            PromptAssemblyRequest(
                companyHandbook = companyHandbook,
                employee = employee,
                currentTaskAndCriteria = promptContent,
                allowedTools = emptyList(),
                includeOutputTemplate = false,
                useStructuredToolFallback = false
            )
        )

        val req = LlmRequest(
            model = routes.primary?.modelId ?: routes.fallback!!.modelId,
            messages = listOf(ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(assembled.systemPrompt)))) +
                assembled.retainedHistory +
                listOf(ChatMessage(MessageRole.USER, listOf(Part.Text(userPrompt)))),
            temperature = 0.2
        )

        val rawText = StringBuilder()
        var streamError: String? = null
        fallbackExecutor.execute(
            routes = routes,
            requestFactory = { route -> req.copy(model = route.modelId) }
        ).collect { event ->
            when (event) {
                is StreamEvent.TextDelta -> rawText.append(event.text)
                is StreamEvent.Error -> streamError = event.message
                else -> Unit
            }
        }
        if (rawText.isEmpty() && streamError != null) {
            throw IllegalStateException(streamError)
        }
        return rawText.toString()
    }

    private suspend fun resolveRepairRoutes(pmRoutes: ResolvedEmployeeRoutes): ResolvedEmployeeRoutes {
        val utility = providerRepository?.observeUtilityModel()?.first()
        val uProv = utility?.providerId?.trim().orEmpty()
        val uModel = utility?.modelId?.trim().orEmpty()
        if (uProv.isNotEmpty() && uModel.isNotEmpty()) {
            val enabled = providerRepository?.observeProviders()?.first()
                ?.any { it.provider.id == uProv && it.provider.enabled } == true
            if (enabled) {
                val utilityRoute = ModelRoute(providerId = uProv, modelId = uModel)
                val fallback = pmRoutes.primary?.takeIf { it != utilityRoute } ?: pmRoutes.fallback
                return ResolvedEmployeeRoutes(
                    primary = utilityRoute,
                    fallback = fallback,
                    temperature = 0.1
                )
            }
        }
        return pmRoutes
    }

    private fun buildPlanningPrompt(
        brief: ProjectBrief,
        budgetCapUsd: Double,
        activeSpecialistList: String
    ): String = buildString {
        appendLine("Project Brief to Plan:")
        appendLine("Title: ${brief.title}")
        appendLine("Objective: ${brief.objective}")
        appendLine("Deliverables: ${brief.deliverables.joinToString(", ")}")
        appendLine("Success Criteria: ${brief.successCriteria.joinToString(", ")}")
        appendLine("Budget Cap: \$$budgetCapUsd")
        appendLine()
        appendLine("Available Active Specialists (Assign ownerId and reviewerId from these ACTIVE IDs strictly. Reviewer must not equal ownerId):")
        appendLine(activeSpecialistList)
        appendLine()
        appendLine("Decompose this brief into an acyclic DAG of tasks adhering strictly to Appendix A rules:")
        appendLine("1. Unique non-blank task IDs; every dependsOnIds entry must exist in tasks.")
        appendLine("2. No dependency cycles (strict DAG).")
        appendLine("3. ownerId and reviewerId must belong to ACTIVE specialists above, and reviewerId != ownerId.")
        appendLine("4. Every deliverable in the brief must map to at least one task (include deliverableRefs and describe it).")
        appendLine("5. Every task must include concrete acceptanceCriteria.")
        appendLine("Output ONLY valid JSON matching this schema:")
        appendLine(
            """
            {
              "tasks": [
                {
                  "id": "task_1",
                  "title": "string",
                  "description": "string",
                  "departmentId": "dept_...",
                  "ownerId": "emp_...",
                  "reviewerId": "emp_...",
                  "riskLevel": "LOW | MEDIUM | HIGH",
                  "acceptanceCriteria": "string",
                  "dependsOnIds": [],
                  "deliverableRefs": ["string"],
                  "expectedOutputs": ["string"],
                  "estimatedTokens": 1000,
                  "estimatedCostUsd": 0.05
                }
              ],
              "totalEstimatedCostUsd": 0.50,
              "summary": "string"
            }
            """.trimIndent()
        )
    }

    private fun buildRepairPrompt(
        brief: ProjectBrief,
        activeSpecialistList: String,
        draftPlan: ProjectPlanDto,
        errors: List<String>
    ): String = buildString {
        appendLine("The previous draft project plan violated Appendix A validation rules:")
        errors.forEachIndexed { i, err ->
            appendLine("${i + 1}. $err")
        }
        appendLine()
        appendLine("Brief Deliverables that MUST be covered: ${brief.deliverables.joinToString(", ")}")
        appendLine("Active Specialists (ONLY use these IDs, and ensure reviewerId != ownerId):")
        appendLine(activeSpecialistList)
        appendLine()
        appendLine("Invalid Draft Plan JSON:")
        appendLine(json.encodeToString(draftPlan))
        appendLine()
        appendLine("Return ONLY a corrected valid ProjectPlan JSON object resolving ALL errors above.")
    }

    private fun extractJsonBlock(raw: String): String {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        return if (start >= 0 && end > start) raw.substring(start, end + 1) else raw
    }
}
