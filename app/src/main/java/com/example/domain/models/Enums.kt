package com.example.domain.models

import kotlinx.serialization.Serializable

/**
 * Supported AI and media provider wire types.
 */
@Serializable
enum class ProviderType {
    ANTHROPIC,
    ANTHROPIC_COMPAT,
    OPENAI,
    GEMINI,
    OPENAI_COMPAT,
    AZURE_OPENAI,
    LOCAL,
    VIDEO_ENDPOINT
}

@Serializable
enum class EmployeeStatus {
    ACTIVE,
    DORMANT,
    FIRED
}

@Serializable
enum class ProjectStatus {
    DRAFT,
    INTAKE,
    CLARIFYING,
    ROUTING,
    PLANNING,
    AWAITING_APPROVAL,
    EXECUTING,
    PAUSED,
    FINAL_REVIEW,
    AWAITING_SIGNOFF,
    DELIVERED,
    FAILED_WITH_REPORT,
    ARCHIVED,
    STOPPED,
    FAILED
}

@Serializable
enum class AutonomyLevel {
    AUTONOMOUS,
    BALANCED,
    MANUAL
}

@Serializable
enum class AskQuestionsMode {
    BLOCKERS_ONLY,
    NEVER,
    WHEN_AMBIGUOUS
}

@Serializable
enum class ReviewStrictness {
    RELAXED,
    STANDARD,
    STRICT
}

@Serializable
enum class TaskStatus {
    Backlog,
    InProgress,
    InReview,
    Rework,
    Done,
    Blocked
}

@Serializable
enum class RiskLevel {
    LOW,
    MEDIUM,
    HIGH
}

@Serializable
enum class MessageScope {
    CHANNEL,
    DM,
    MEETING,
    OPS
}

@Serializable
enum class MeetingType {
    Kickoff,
    WorkingSession,
    DesignReview,
    Crisis,
    FinalReview
}

@Serializable
enum class ReviewTier {
    PEER,
    HEAD,
    QA,
    FINAL
}

@Serializable
enum class ApprovalKind {
    PLAN,
    BUDGET,
    CHANGE_REQUEST,
    EXTERNAL_ACTION,
    SIGN_OFF,
    ESCALATION,
    TERMUX_COMMAND,
    DEVICE_WRITE,
    MCP_ACTION
}

@Serializable
enum class ApprovalStatus {
    PENDING,
    APPROVED,
    REJECTED
}

@Serializable
enum class AppLanguage(val code: String) {
    AR("ar"),
    EN("en");

    companion object {
        fun fromCode(code: String?): AppLanguage =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: AR
    }
}

@Serializable
enum class AppThemeMode(val code: String) {
    SYSTEM("system"),
    DARK("dark"),
    LIGHT("light");

    companion object {
        fun fromCode(code: String?): AppThemeMode =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: DARK
    }
}
