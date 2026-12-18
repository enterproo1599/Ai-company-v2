package com.example.domain.statemachine

import com.example.domain.models.ProjectStatus
import com.example.domain.models.TaskStatus

class InvalidStateTransitionException(
    val entityType: String,
    val fromState: String,
    val toState: String,
    detail: String? = null
) : IllegalStateException(
    buildString {
        append("Invalid $entityType state transition: $fromState -> $toState")
        if (!detail.isNullOrBlank()) {
            append(" ($detail)")
        }
    }
)

/**
 * Deterministic Project state machine per Section 7:
 * DRAFT -> INTAKE -> CLARIFYING|ROUTING
 * CLARIFYING -> INTAKE (or ROUTING when intake passes)
 * ROUTING -> PLANNING -> AWAITING_APPROVAL -> EXECUTING
 * EXECUTING <-> PAUSED
 * EXECUTING -> FINAL_REVIEW -> AWAITING_SIGNOFF -> DELIVERED -> ARCHIVED
 * FINAL_REVIEW -> EXECUTING (rework)
 * Any non-terminal state -> STOPPED | FAILED
 */
object ProjectStateMachine {

    private val terminalStates = setOf(
        ProjectStatus.ARCHIVED,
        ProjectStatus.STOPPED,
        ProjectStatus.FAILED
    )

    private val allowedMap: Map<ProjectStatus, Set<ProjectStatus>> = mapOf(
        ProjectStatus.DRAFT to setOf(ProjectStatus.INTAKE),
        ProjectStatus.INTAKE to setOf(ProjectStatus.CLARIFYING, ProjectStatus.ROUTING),
        ProjectStatus.CLARIFYING to setOf(ProjectStatus.INTAKE, ProjectStatus.ROUTING),
        ProjectStatus.ROUTING to setOf(ProjectStatus.PLANNING),
        ProjectStatus.PLANNING to setOf(ProjectStatus.AWAITING_APPROVAL, ProjectStatus.EXECUTING),
        ProjectStatus.AWAITING_APPROVAL to setOf(ProjectStatus.EXECUTING, ProjectStatus.PLANNING),
        ProjectStatus.EXECUTING to setOf(ProjectStatus.PAUSED, ProjectStatus.FINAL_REVIEW, ProjectStatus.FAILED_WITH_REPORT),
        ProjectStatus.PAUSED to setOf(ProjectStatus.EXECUTING, ProjectStatus.FAILED_WITH_REPORT),
        ProjectStatus.FINAL_REVIEW to setOf(ProjectStatus.AWAITING_SIGNOFF, ProjectStatus.EXECUTING, ProjectStatus.FAILED_WITH_REPORT),
        ProjectStatus.AWAITING_SIGNOFF to setOf(ProjectStatus.DELIVERED, ProjectStatus.FINAL_REVIEW),
        ProjectStatus.DELIVERED to setOf(ProjectStatus.ARCHIVED),
        ProjectStatus.FAILED_WITH_REPORT to setOf(ProjectStatus.EXECUTING, ProjectStatus.ARCHIVED),
        ProjectStatus.ARCHIVED to emptySet(),
        ProjectStatus.STOPPED to emptySet(),
        ProjectStatus.FAILED to emptySet()
    )

    fun canTransition(from: ProjectStatus, to: ProjectStatus): Boolean {
        if (from in terminalStates) return false
        if (to == ProjectStatus.STOPPED || to == ProjectStatus.FAILED || to == ProjectStatus.FAILED_WITH_REPORT) return true
        return to in allowedMap[from].orEmpty()
    }

    fun requireTransition(from: ProjectStatus, to: ProjectStatus): ProjectStatus {
        if (!canTransition(from, to)) {
            throw InvalidStateTransitionException("Project", from.name, to.name)
        }
        return to
    }

    fun isTerminal(status: ProjectStatus): Boolean = status in terminalStates
}

/**
 * Deterministic Task state machine per Section 7:
 * Backlog -> InProgress (when dependencies Done & slot free)
 * InProgress -> InReview | Blocked
 * InReview -> Done | Rework
 * Rework -> InProgress (reworkCount < 2) | Blocked (escalated to Chairman)
 * Blocked -> InProgress
 * Done -> (terminal)
 */
object TaskStateMachine {

    const val MAX_REWORK_COUNT = 2

    fun canTransition(
        from: TaskStatus,
        to: TaskStatus,
        reworkCount: Int = 0,
        maxReworkCount: Int = MAX_REWORK_COUNT
    ): Boolean = when (from) {
        TaskStatus.Backlog -> to == TaskStatus.InProgress
        TaskStatus.InProgress -> to == TaskStatus.InReview || to == TaskStatus.Blocked
        TaskStatus.InReview -> to == TaskStatus.Done || to == TaskStatus.Rework
        TaskStatus.Rework -> when (to) {
            TaskStatus.InProgress -> reworkCount < maxReworkCount.coerceIn(1, 5)
            TaskStatus.Blocked -> true
            else -> false
        }
        TaskStatus.Blocked -> to == TaskStatus.InProgress
        TaskStatus.Done -> false
    }

    fun requireTransition(
        from: TaskStatus,
        to: TaskStatus,
        reworkCount: Int = 0,
        maxReworkCount: Int = MAX_REWORK_COUNT
    ): TaskStatus {
        val effectiveLimit = maxReworkCount.coerceIn(1, 5)
        if (!canTransition(from, to, reworkCount, effectiveLimit)) {
            val detail = if (from == TaskStatus.Rework && to == TaskStatus.InProgress && reworkCount >= effectiveLimit) {
                "reworkCount=$reworkCount reached max $effectiveLimit; must escalate to Blocked"
            } else null
            throw InvalidStateTransitionException("Task", from.name, to.name, detail)
        }
        return to
    }
}
