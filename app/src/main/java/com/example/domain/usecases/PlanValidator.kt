package com.example.domain.usecases

import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectBrief
import com.example.domain.models.ProjectPlanDto
import java.util.Locale
import kotlin.math.ceil

data class PlanValidationResult(
    val errors: List<String>,
    val warnings: List<String>,
    val normalizedTotalCostUsd: Double
) {
    val isValid: Boolean get() = errors.isEmpty()
}

class PlanValidationException(
    val violations: List<String>
) : IllegalStateException("Plan validation failed: ${violations.joinToString("; ")}")

object PlanValidator {

    private val STOP_WORDS = setOf(
        "the", "and", "for", "with", "from", "into", "that", "this", "are", "was", "will",
        "file", "report", "document", "output", "using", "based"
    )

    fun validate(
        plan: ProjectPlanDto,
        brief: ProjectBrief,
        allEmployees: List<EmployeeEntity>,
        budgetCapUsd: Double = brief.estimatedBudgetUsd
    ): PlanValidationResult {
        val errors = mutableListOf<String>()
        val warnings = mutableListOf<String>()

        if (plan.tasks.isEmpty()) {
            errors.add("Plan must contain at least one task.")
            return PlanValidationResult(errors, warnings, 0.0)
        }

        // 1. Unique, non-blank task IDs
        val seenIds = mutableSetOf<String>()
        val duplicateIds = mutableSetOf<String>()
        plan.tasks.forEachIndexed { index, task ->
            val id = task.id.trim()
            if (id.isEmpty()) {
                errors.add("Task at index $index has a blank ID.")
            } else if (!seenIds.add(id)) {
                duplicateIds.add(id)
            }
        }
        duplicateIds.forEach { dup ->
            errors.add("Duplicate task ID: $dup")
        }

        val validTaskIds = seenIds.toSet()

        // 2. Every dependsOnIds exists and no self-dependency
        plan.tasks.forEach { task ->
            task.dependsOnIds.forEach { depId ->
                when {
                    depId == task.id -> errors.add("Task ${task.id} cannot depend on itself.")
                    depId !in validTaskIds -> errors.add("Task ${task.id} depends on unknown task '$depId'.")
                }
            }
        }

        // 3. Cycle detection (3-color DFS)
        val cyclePath = findDependencyCycle(plan.tasks)
        if (cyclePath != null) {
            errors.add("Dependency cycle detected: ${cyclePath.joinToString(" -> ")}")
        }

        // 4. Owner & Reviewer existence, ACTIVE status, and reviewer != owner
        val employeeById = allEmployees.associateBy { it.id }
        plan.tasks.forEach { task ->
            val owner = employeeById[task.ownerId]
            if (owner == null) {
                errors.add("Task ${task.id} assigns unknown ownerId '${task.ownerId}'.")
            } else if (owner.status != EmployeeStatus.ACTIVE) {
                errors.add("Task ${task.id} assigns non-active ownerId '${task.ownerId}' (${owner.status}).")
            }

            val reviewer = employeeById[task.reviewerId]
            if (reviewer == null) {
                errors.add("Task ${task.id} assigns unknown reviewerId '${task.reviewerId}'.")
            } else if (reviewer.status != EmployeeStatus.ACTIVE) {
                errors.add("Task ${task.id} assigns non-active reviewerId '${task.reviewerId}' (${reviewer.status}).")
            }

            if (task.ownerId == task.reviewerId) {
                errors.add("Task ${task.id} violates Appendix A: reviewerId must differ from ownerId (${task.ownerId}).")
            }

            // 5. At least one acceptance criterion
            if (task.acceptanceCriteria.isBlank()) {
                errors.add("Task ${task.id} must have at least one acceptance criterion.")
            }
        }

        // 6. Deliverable coverage
        brief.deliverables
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .forEach { deliverable ->
                val covered = plan.tasks.any { task -> isDeliverableCoveredByTask(deliverable, task) }
                if (!covered) {
                    errors.add("Deliverable '$deliverable' from brief is not covered by any task.")
                }
            }

        // 7. Budget cap check (warning only — never silently trim!)
        val sumCost = plan.tasks.sumOf { it.estimatedCostUsd.coerceAtLeast(0.0) }
        if (budgetCapUsd > 0.0 && sumCost > budgetCapUsd + 1e-6) {
            warnings.add(
                String.format(
                    Locale.US,
                    "Estimated total cost ($%.2f) exceeds budget cap ($%.2f).",
                    sumCost,
                    budgetCapUsd
                )
            )
        }

        return PlanValidationResult(
            errors = errors,
            warnings = warnings,
            normalizedTotalCostUsd = sumCost
        )
    }

    fun findDependencyCycle(tasks: List<PlannedTaskDto>): List<String>? {
        val taskIds = tasks.map { it.id }.toSet()
        val depsByTask = tasks.associate { t ->
            t.id to t.dependsOnIds.filter { it in taskIds }
        }
        val state = mutableMapOf<String, Int>() // 0 = unvisited, 1 = visiting, 2 = visited
        val stack = mutableListOf<String>()

        fun dfs(node: String): List<String>? {
            state[node] = 1
            stack.add(node)
            val deps = depsByTask[node].orEmpty()
            for (dep in deps) {
                when (state[dep] ?: 0) {
                    1 -> {
                        val idx = stack.indexOf(dep)
                        return if (idx >= 0) stack.subList(idx, stack.size) + dep else listOf(node, dep)
                    }
                    0 -> {
                        val found = dfs(dep)
                        if (found != null) return found
                    }
                }
            }
            stack.removeAt(stack.size - 1)
            state[node] = 2
            return null
        }

        for (task in tasks) {
            if ((state[task.id] ?: 0) == 0) {
                val found = dfs(task.id)
                if (found != null) return found
            }
        }
        return null
    }

    /**
     * Groups persisted tasks into topological execution waves for the Dependency View.
     * Wave 0 has no predecessors; Wave N contains tasks whose predecessors all reside in Waves < N.
     */
    fun computeTaskWaves(
        tasks: List<TaskEntity>,
        dependencies: List<TaskDependencyEntity>
    ): List<List<TaskEntity>> {
        if (tasks.isEmpty()) return emptyList()
        val taskMap = tasks.associateBy { it.id }
        val preds = dependencies
            .filter { it.taskId in taskMap && it.dependsOnTaskId in taskMap }
            .groupBy({ it.taskId }, { it.dependsOnTaskId })

        val waveMemo = mutableMapOf<String, Int>()
        val visiting = mutableSetOf<String>()

        fun waveOf(taskId: String): Int {
            waveMemo[taskId]?.let { return it }
            if (!visiting.add(taskId)) return 0
            val p = preds[taskId].orEmpty()
            val w = if (p.isEmpty()) 0 else (p.maxOf { waveOf(it) } + 1)
            visiting.remove(taskId)
            waveMemo[taskId] = w
            return w
        }

        tasks.forEach { waveOf(it.id) }
        return tasks.groupBy { waveMemo[it.id] ?: 0 }
            .toSortedMap()
            .values
            .toList()
    }

    private fun isDeliverableCoveredByTask(deliverable: String, task: PlannedTaskDto): Boolean {
        val normDeliv = deliverable.lowercase(Locale.ROOT).trim()
        if (task.deliverableRefs.any { ref ->
                val r = ref.lowercase(Locale.ROOT).trim()
                r.isNotEmpty() && (r == normDeliv || r.contains(normDeliv) || normDeliv.contains(r))
            }
        ) {
            return true
        }

        val searchable = buildString {
            append(task.title)
            append(' ')
            append(task.description)
            append(' ')
            append(task.acceptanceCriteria)
            append(' ')
            append(task.expectedOutputs.joinToString(" "))
            append(' ')
            append(task.deliverableRefs.joinToString(" "))
        }.lowercase(Locale.ROOT)

        if (searchable.contains(normDeliv)) return true

        val tokens = normDeliv
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 && it !in STOP_WORDS }
            .distinct()

        if (tokens.isEmpty()) return searchable.contains(normDeliv)
        val matched = tokens.count { token -> searchable.contains(token) }
        val threshold = ceil(tokens.size * 0.5).toInt().coerceAtLeast(1)
        return matched >= threshold
    }
}
