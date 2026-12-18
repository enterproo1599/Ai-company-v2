package com.example.domain.models

import kotlinx.serialization.Serializable

@Serializable
data class ProjectBrief(
    val title: String = "",
    val objective: String = "",
    val scopeIn: List<String> = emptyList(),
    val scopeOut: List<String> = emptyList(),
    val deliverables: List<String> = emptyList(),
    val successCriteria: List<String> = emptyList(),
    val estimatedBudgetUsd: Double = 1.00,
    val assumptions: List<String> = emptyList()
)

@Serializable
data class ClarifyingQuestionItem(
    val questionNumber: Int = 1,
    val question: String = "",
    val rationale: String = ""
)

@Serializable
data class CeoIntakeResult(
    val isReady: Boolean = false,
    val brief: ProjectBrief? = null,
    val questions: List<ClarifyingQuestionItem> = emptyList(),
    val assumptions: List<String> = emptyList(),
    val externalBlockers: List<String> = emptyList()
)

@Serializable
data class DepartmentRoutingSelection(
    val departmentId: String = "",
    val departmentName: String = "",
    val rationale: String = "",
    val assignedSpecialists: List<String> = emptyList()
)

@Serializable
data class CooRoutingResult(
    val primaryDepartments: List<DepartmentRoutingSelection> = emptyList(),
    val supportingDepartments: List<DepartmentRoutingSelection> = emptyList(),
    val executiveSummary: String = ""
)
