package com.example.domain.engine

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

/**
 * Deterministic-first router deciding whether a Chairman request runs immediately as a fast
 * SOLO agent run (default) or escalates to a multi-department PROJECT pipeline.
 */
object RunRouter {
    private val PROJECT_KEYWORDS = listOf(
        "full project", "multi-department", "company plan", "launch campaign", "business plan",
        "end-to-end", "roadmap", "committee", "board review", "multiple deliverables",
        "مشروع متكامل", "خطة شركة", "فريق عمل", "عدة أقسام", "حملة متكاملة", "دراسة جدوى"
    )

    private val DEPT_SIGNAL_GROUPS = mapOf(
        "engineering" to listOf("code", "app", "api", "script", "database", "sql", "bug", "test", "كود", "تطبيق", "برمجة"),
        "marketing" to listOf("marketing", "campaign", "seo", "social media", "ads", "copywriting", "تسويق", "حملة", "إعلان"),
        "finance" to listOf("budget", "pricing", "forecast", "revenue", "pnl", "financial", "ميزانية", "تسعير", "مالي", "إيرادات"),
        "legal" to listOf("contract", "gdpr", "policy", "compliance", "terms", "legal", "عقد", "قانوني", "سياسة", "امتثال"),
        "design" to listOf("ui", "ux", "brand", "storyboard", "video", "mockup", "تصميم", "هوية", "فيديو"),
        "research" to listOf("research", "competitor", "market", "benchmark", "cite", "بحث", "منافسين", "سوق")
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
