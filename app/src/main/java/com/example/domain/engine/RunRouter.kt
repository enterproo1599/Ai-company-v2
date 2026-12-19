package com.example.domain.engine

import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.RoleCapabilityProfile
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.util.concurrent.ConcurrentHashMap

enum class RoutedExecutionMode {
    SOLO,
    PROJECT
}

data class RouteDecision(
    val mode: RoutedExecutionMode,
    val suggestedEmployeeId: String = "emp_dev",
    val reason: String,
    val multiDepartmentSignals: List<String> = emptyList()
)

enum class RouterV2Mode {
    SOLO,
    PROJECT,
    CLARIFY
}

enum class RouterRisk {
    LOW,
    MED,
    HIGH
}

data class RouteV2Decision(
    val mode: RouterV2Mode,
    val employeeId: String,
    val employeeTitle: String,
    val toolsets: List<String>,
    val risk: RouterRisk,
    val clarifyQuestion: String? = null,
    val reason: String,
    val planMode: Boolean = false,
    val fromCache: Boolean = false,
    val usedLlmTriage: Boolean = false
) {
    fun chipLabel(): String {
        val modeLabel = when {
            planMode -> "Plan"
            mode == RouterV2Mode.SOLO -> "Solo"
            mode == RouterV2Mode.PROJECT -> "Project"
            else -> "Clarify"
        }
        val groupStr = toolsets.joinToString(", ").ifEmpty { "core" }
        return "$modeLabel · $employeeTitle · $groupStr"
    }
}

fun interface RouterTriageLlm {
    suspend fun classifyJson(systemPrompt: String, userPrompt: String): String?
}

/**
 * Deterministic-first router deciding whether a Chairman request runs immediately as a fast
 * SOLO agent run (default) or escalates to a multi-department PROJECT pipeline.
 */
object RunRouter {
    internal val PROJECT_KEYWORDS = listOf(
        "full project", "multi-department", "company plan", "launch campaign", "business plan",
        "end-to-end", "roadmap", "committee", "board review", "multiple deliverables",
        "مشروع متكامل", "خطة شركة", "فريق عمل", "عدة أقسام", "حملة متكاملة", "دراسة جدوى"
    )

    internal val DEPT_SIGNAL_GROUPS = mapOf(
        "engineering" to listOf("code", "app", "api", "script", "database", "sql", "bug", "test", "python", "kotlin", "debug", "كود", "تطبيق", "برمجة"),
        "marketing" to listOf("marketing", "campaign", "seo", "social media", "ads", "copywriting", "تسويق", "حملة", "إعلان"),
        "finance" to listOf("budget", "pricing", "forecast", "revenue", "pnl", "financial", "excel", "csv", "spreadsheet", "ميزانية", "تسعير", "مالي", "إيرادات", "اكسل"),
        "legal" to listOf("contract", "gdpr", "policy", "compliance", "terms", "legal", "عقد", "قانوني", "سياسة", "امتثال"),
        "design" to listOf("ui", "ux", "brand", "storyboard", "video", "mockup", "تصميم", "هوية", "فيديو"),
        "research" to listOf("research", "competitor", "market", "benchmark", "cite", "search", "compare", "بحث", "منافسين", "سوق")
    )

    fun classify(prompt: String, defaultSoloEmployeeId: String = "emp_dev"): RouteDecision {
        val clean = prompt.trim()
        val lower = clean.lowercase()

        val matchedDepts = DEPT_SIGNAL_GROUPS.entries
            .filter { (_, kws) -> kws.any { lower.contains(it) } }
            .map { it.key }

        val explicitProject = PROJECT_KEYWORDS.any { lower.contains(it) }
        val longComplex = clean.length > 500 && matchedDepts.size >= 2

        val suggestedSpecialist = when {
            "engineering" in matchedDepts -> "emp_dev"
            "finance" in matchedDepts -> "emp_cfo"
            "marketing" in matchedDepts -> "emp_cmo"
            "legal" in matchedDepts -> "emp_clo"
            "research" in matchedDepts -> "emp_researcher"
            else -> defaultSoloEmployeeId
        }

        return if (explicitProject || matchedDepts.size >= 3 || longComplex) {
            RouteDecision(
                mode = RoutedExecutionMode.PROJECT,
                suggestedEmployeeId = "emp_ceo",
                reason = when {
                    explicitProject -> "Explicit multi-department/project request detected."
                    matchedDepts.size >= 3 -> "Request spans ${matchedDepts.size} departments (${matchedDepts.joinToString(", ")})."
                    else -> "Long multi-domain request (${clean.length} chars) spans ${matchedDepts.joinToString(", ")}."
                },
                multiDepartmentSignals = matchedDepts
            )
        } else {
            RouteDecision(
                mode = RoutedExecutionMode.SOLO,
                suggestedEmployeeId = suggestedSpecialist,
                reason = "Single-focus request routed directly to fast SOLO agent execution.",
                multiDepartmentSignals = matchedDepts
            )
        }
    }
}

/**
 * Two-stage hybrid Router v2 (Phase G1 / RC10):
 * 1. Fast-path explicit slash commands (`/plan`, `/solo`, `/project`) & unmistakable project triggers.
 * 2. Normalized-prompt cache + cheap utility-LLM JSON triage with capability-profile employee
 *    matching and deterministic keyword fallback on failure/low-cost mode.
 */
class RouterV2(
    private val triageLlm: RouterTriageLlm? = null,
    private val lowCostModeProvider: suspend () -> Boolean = { false }
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val cache = ConcurrentHashMap<String, RouteV2Decision>()

    fun clearCache() {
        cache.clear()
    }

    suspend fun route(
        prompt: String,
        employees: List<EmployeeEntity> = emptyList()
    ): RouteV2Decision {
        val trimmed = prompt.trim()
        val lower = trimmed.lowercase()
        val activeEmployees = employees.filter { it.status == EmployeeStatus.ACTIVE }.ifEmpty { employees }

        // Stage 1: Explicit slash fast paths
        if (lower.startsWith("/plan")) {
            val rest = trimmed.removePrefix("/plan").trim().ifEmpty { trimmed }
            val picked = pickBestEmployeeByCapabilities(rest, activeEmployees, preferExecutive = false)
            return RouteV2Decision(
                mode = RouterV2Mode.SOLO,
                employeeId = picked.first,
                employeeTitle = picked.second,
                toolsets = inferToolsets(rest),
                risk = inferRisk(rest),
                reason = "Fast-path /plan slash command.",
                planMode = true
            )
        }
        if (lower.startsWith("/solo")) {
            val rest = trimmed.removePrefix("/solo").trim().ifEmpty { trimmed }
            val picked = pickBestEmployeeByCapabilities(rest, activeEmployees, preferExecutive = false)
            return RouteV2Decision(
                mode = RouterV2Mode.SOLO,
                employeeId = picked.first,
                employeeTitle = picked.second,
                toolsets = inferToolsets(rest),
                risk = inferRisk(rest),
                reason = "Fast-path /solo slash command."
            )
        }
        if (lower.startsWith("/project")) {
            val exec = pickBestEmployeeByCapabilities(trimmed, activeEmployees, preferExecutive = true)
            return RouteV2Decision(
                mode = RouterV2Mode.PROJECT,
                employeeId = exec.first,
                employeeTitle = exec.second,
                toolsets = (inferToolsets(trimmed) + listOf("delegate", "board")).distinct(),
                risk = RouterRisk.MED,
                reason = "Fast-path /project slash command."
            )
        }

        // Fast-path obvious multi-department project requests
        if (RunRouter.PROJECT_KEYWORDS.any { lower.contains(it) }) {
            val exec = pickBestEmployeeByCapabilities(trimmed, activeEmployees, preferExecutive = true)
            return RouteV2Decision(
                mode = RouterV2Mode.PROJECT,
                employeeId = exec.first,
                employeeTitle = exec.second,
                toolsets = (inferToolsets(trimmed) + listOf("docs", "board", "delegate")).distinct(),
                risk = inferRisk(trimmed),
                reason = "Fast-path multi-department project keywords matched."
            )
        }

        val cacheKey = normalizePrompt(trimmed)
        cache[cacheKey]?.let { cached ->
            return cached.copy(fromCache = true)
        }

        // Stage 2: Utility-LLM JSON triage when available and not in Low-cost mode
        val lowCost = runCatching { lowCostModeProvider() }.getOrDefault(false)
        if (triageLlm != null && !lowCost) {
            val llmResult = runTriageLlm(trimmed, activeEmployees)
            if (llmResult != null) {
                cache[cacheKey] = llmResult
                return llmResult
            }
        }

        // Heuristic + capability-profile fallback
        val fallbackDecision = buildHeuristicDecision(trimmed, activeEmployees)
        cache[cacheKey] = fallbackDecision
        return fallbackDecision
    }

    private suspend fun runTriageLlm(
        prompt: String,
        activeEmployees: List<EmployeeEntity>
    ): RouteV2Decision? {
        val rosterLines = if (activeEmployees.isEmpty()) {
            "Default roles available: Engineer, Analyst, Researcher, Writer, Executive."
        } else {
            activeEmployees.joinToString("\n") { emp ->
                val profile = RoleCapabilityProfile.inferForEmployee(emp.id, emp.title)
                "- id=${emp.id} | title=${emp.title} | profile=${profile.name} | dept=${emp.departmentId}"
            }
        }
        val sys = """
            Classify the Chairman's request into strict JSON ONLY:
            {"mode":"SOLO|PROJECT|CLARIFY","employee":"id","toolsets":["core","docs"],"risk":"low|med|high","clarify":"one short question with options or null","reason":"short reason"}
            Rules:
            - Default to SOLO for single-owner coding, research, writing, file creation, math, or analysis tasks.
            - Use PROJECT only for genuine multi-department initiatives spanning 3+ functions.
            - Use CLARIFY only when the request is deeply ambiguous and cannot safely proceed without 1 concise question.
            - Available toolsets: core, docs, web+, memory+skills, board, cron, media, delegate.
            Available employees:
            $rosterLines
        """.trimIndent()
        val raw = runCatching { triageLlm?.classifyJson(sys, prompt) }.getOrNull() ?: return null
        val jsonSlice = extractJsonObjectSlice(raw) ?: return null
        val obj = runCatching { json.parseToJsonElement(jsonSlice) as? JsonObject }.getOrNull() ?: return null

        val modeStr = (obj["mode"] as? JsonPrimitive)?.content?.trim()?.uppercase() ?: return null
        val mode = when (modeStr) {
            "SOLO" -> RouterV2Mode.SOLO
            "PROJECT" -> RouterV2Mode.PROJECT
            "CLARIFY" -> RouterV2Mode.CLARIFY
            else -> return null
        }

        val requestedEmp = (obj["employee"] as? JsonPrimitive)?.content?.trim().orEmpty()
        val matchedEmp = activeEmployees.firstOrNull { it.id == requestedEmp }
        val (empId, empTitle) = if (matchedEmp != null) {
            matchedEmp.id to matchedEmp.title
        } else {
            pickBestEmployeeByCapabilities(
                prompt = prompt,
                activeEmployees = activeEmployees,
                preferExecutive = mode == RouterV2Mode.PROJECT
            )
        }

        val parsedToolsets = (obj["toolsets"] as? JsonArray)
            ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.lowercase() }
            ?.filter { it in VALID_TOOLSET_IDS }
            ?.distinct()
            ?.takeIf { it.isNotEmpty() }
            ?: inferToolsets(prompt)

        val risk = when ((obj["risk"] as? JsonPrimitive)?.content?.trim()?.lowercase()) {
            "high" -> RouterRisk.HIGH
            "med", "medium" -> RouterRisk.MED
            else -> RouterRisk.LOW
        }
        val clarifyQ = (obj["clarify"] as? JsonPrimitive)?.content?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals("null", ignoreCase = true) }
        val effectiveMode = if (mode == RouterV2Mode.CLARIFY && clarifyQ.isNullOrBlank()) RouterV2Mode.SOLO else mode
        val reason = (obj["reason"] as? JsonPrimitive)?.content?.trim().orEmpty()
            .ifEmpty { "Classified by hybrid triage LLM." }

        return RouteV2Decision(
            mode = effectiveMode,
            employeeId = empId,
            employeeTitle = empTitle,
            toolsets = ("core" + parsedToolsets).let { listOf("core") + parsedToolsets.filterNot { g -> g == "core" } },
            risk = risk,
            clarifyQuestion = if (effectiveMode == RouterV2Mode.CLARIFY) clarifyQ else null,
            reason = reason,
            usedLlmTriage = true
        )
    }

    private fun buildHeuristicDecision(prompt: String, activeEmployees: List<EmployeeEntity>): RouteV2Decision {
        val lower = prompt.lowercase()
        val matchedDepts = RunRouter.DEPT_SIGNAL_GROUPS.entries
            .filter { (_, kws) -> kws.any { lower.contains(it) } }
            .map { it.key }

        val isAmbiguous = prompt.split(Regex("\\s+")).size <= 2 &&
            matchedDepts.isEmpty() &&
            AMBIGUOUS_SHORT_HINTS.any { lower == it || lower.startsWith("$it ") }

        if (isAmbiguous) {
            val defaultEmp = pickBestEmployeeByCapabilities(prompt, activeEmployees, preferExecutive = false)
            return RouteV2Decision(
                mode = RouterV2Mode.CLARIFY,
                employeeId = defaultEmp.first,
                employeeTitle = defaultEmp.second,
                toolsets = listOf("core"),
                risk = RouterRisk.LOW,
                clarifyQuestion = "Which deliverable or topic should I focus on first?",
                reason = "Underspecified request — asking 1 concise clarifying question."
            )
        }

        val isProject = matchedDepts.size >= 3 || (prompt.length > 500 && matchedDepts.size >= 2)
        val picked = pickBestEmployeeByCapabilities(prompt, activeEmployees, preferExecutive = isProject)
        return RouteV2Decision(
            mode = if (isProject) RouterV2Mode.PROJECT else RouterV2Mode.SOLO,
            employeeId = picked.first,
            employeeTitle = picked.second,
            toolsets = inferToolsets(prompt),
            risk = inferRisk(prompt),
            reason = if (isProject) {
                "Heuristic routed multi-domain task (${matchedDepts.joinToString(", ")}) to PROJECT."
            } else {
                "Heuristic matched capability profile '${picked.second}' for SOLO execution."
            }
        )
    }

    private fun pickBestEmployeeByCapabilities(
        prompt: String,
        activeEmployees: List<EmployeeEntity>,
        preferExecutive: Boolean
    ): Pair<String, String> {
        val neededTools = inferNeededCapabilities(prompt)
        val lower = prompt.lowercase()

        if (activeEmployees.isEmpty()) {
            val legacy = RunRouter.classify(prompt)
            val profile = RoleCapabilityProfile.inferForEmployee(legacy.suggestedEmployeeId, legacy.suggestedEmployeeId)
            val fallbackTitle = when (profile) {
                RoleCapabilityProfile.ENGINEER -> "Engineer"
                RoleCapabilityProfile.ANALYST -> "Analyst"
                RoleCapabilityProfile.WRITER -> "Writer"
                RoleCapabilityProfile.EXECUTIVE -> "Executive"
                RoleCapabilityProfile.OPERATOR -> "Operator"
                RoleCapabilityProfile.READ_ONLY_RESEARCH -> "Researcher"
            }
            return legacy.suggestedEmployeeId to fallbackTitle
        }

        val candidates = if (!preferExecutive) {
            val nonExec = activeEmployees.filter {
                RoleCapabilityProfile.inferForEmployee(it.id, it.title) != RoleCapabilityProfile.EXECUTIVE
            }
            nonExec.ifEmpty { activeEmployees }
        } else {
            val execs = activeEmployees.filter {
                RoleCapabilityProfile.inferForEmployee(it.id, it.title) == RoleCapabilityProfile.EXECUTIVE
            }
            execs.ifEmpty { activeEmployees }
        }

        val best = candidates.maxByOrNull { emp ->
            val profile = RoleCapabilityProfile.inferForEmployee(emp.id, emp.title)
            val capOverlap = (profile.allowedTools intersect neededTools).size * 10
            val titleMatch = emp.title.lowercase().split(Regex("\\W+")).count { it.length >= 3 && lower.contains(it) } * 12
            val expertiseMatch = emp.expertiseJson.lowercase().split(Regex("[^a-z0-9]+")).count { it.length >= 3 && lower.contains(it) } * 6
            val domainBoost = when {
                (lower.contains("excel") || lower.contains("xlsx") || lower.contains("spreadsheet") || lower.contains("budget") || lower.contains("revenue") || lower.contains("margin") || lower.contains("forecast") || lower.contains("pricing") || lower.contains("اكسل")) &&
                    profile == RoleCapabilityProfile.ANALYST -> 35
                (lower.contains("research") || lower.contains("competitor") || lower.contains("benchmark") || lower.contains("cite") || lower.contains("citation") || lower.contains("search") || lower.contains("compare") || lower.contains("بحث")) &&
                    profile == RoleCapabilityProfile.READ_ONLY_RESEARCH -> 35
                (lower.contains("code") || lower.contains("python") || lower.contains("kotlin") || lower.contains("script") || lower.contains("bug") || lower.contains("pytest") || lower.contains("debug") || lower.contains("api") || lower.contains("refactor")) &&
                    profile == RoleCapabilityProfile.ENGINEER -> 30
                (lower.contains("write") || lower.contains("blog") || lower.contains("marketing") || lower.contains("copy") || lower.contains("article") || lower.contains("pdf")) &&
                    profile == RoleCapabilityProfile.WRITER -> 30
                else -> 0
            }
            capOverlap + titleMatch + expertiseMatch + domainBoost
        } ?: activeEmployees.first()

        return best.id to best.title
    }

    private fun inferNeededCapabilities(prompt: String): Set<String> {
        val low = prompt.lowercase()
        return buildSet {
            add("file.read")
            if (listOf("code", "python", "kotlin", "script", "bug", "test", "patch", "repo", "برمجة", "كود").any { low.contains(it) }) {
                addAll(listOf("file.patch", "shell.exec", "code.run", "file.edit"))
            }
            if (listOf("excel", "xlsx", "csv", "budget", "calc", "forecast", "pricing", "اكسل", "ميزانية").any { low.contains(it) }) {
                addAll(listOf("calc.eval", "doc.create", "code.run", "file.write"))
            }
            if (listOf("research", "search", "web", "source", "cite", "url", "compare", "بحث").any { low.contains(it) }) {
                addAll(listOf("web.search", "web.read", "kb.search"))
            }
            if (listOf("write", "article", "report", "pdf", "docx", "marketing", "تقرير").any { low.contains(it) }) {
                addAll(listOf("doc.create", "file.write"))
            }
            if (listOf("schedule", "cron", "notify", "telegram", "deploy").any { low.contains(it) }) {
                addAll(listOf("cron.create", "notify.send", "shell.exec"))
            }
        }
    }

    private fun inferToolsets(prompt: String): List<String> =
        ToolsetResolver.inferGroupsForGoal(prompt).map { it.id }.distinct()

    private fun inferRisk(prompt: String): RouterRisk {
        val low = prompt.lowercase()
        return when {
            listOf("delete", "rm ", "deploy", "push", "install", "send telegram", "production", "حذف", "نشر").any { low.contains(it) } -> RouterRisk.HIGH
            listOf("edit", "patch", "python", "script", "excel", "write", "run", "shell", "exec").any { low.contains(it) } -> RouterRisk.MED
            else -> RouterRisk.LOW
        }
    }

    private fun normalizePrompt(raw: String): String =
        raw.lowercase().replace(Regex("\\s+"), " ").trim()

    private fun extractJsonObjectSlice(raw: String): String? {
        val start = raw.indexOf('{')
        val end = raw.lastIndexOf('}')
        return if (start >= 0 && end > start) raw.substring(start, end + 1) else null
    }

    companion object {
        private val VALID_TOOLSET_IDS = setOf("core", "docs", "web+", "memory+skills", "board", "cron", "media", "delegate", "device", "mcp", "speech")
        private val AMBIGUOUS_SHORT_HINTS = setOf("help", "do it", "fix it", "start", "run", "ساعدني", "ابدأ", "نفذ")
    }
}
