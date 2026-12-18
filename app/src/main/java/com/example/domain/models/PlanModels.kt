package com.example.domain.models

import kotlinx.serialization.Serializable

@Serializable
data class PlannedTaskDto(
    val id: String,
    val title: String,
    val description: String,
    val departmentId: String = "",
    val ownerId: String,
    val reviewerId: String,
    val riskLevel: RiskLevel,
    val acceptanceCriteria: String,
    val dependsOnIds: List<String> = emptyList(),
    val deliverableRefs: List<String> = emptyList(),
    val expectedOutputs: List<String> = emptyList(),
    val deadline: String? = null,
    val estimatedTokens: Int = 1000,
    val estimatedInTokens: Int = 0,
    val estimatedOutTokens: Int = 0,
    val estimatedCostUsd: Double = 0.05
)

@Serializable
data class ProjectPlanDto(
    val tasks: List<PlannedTaskDto>,
    val totalEstimatedCostUsd: Double,
    val summary: String,
    val budgetWarning: String? = null
)

@Serializable
data class ChangeRequestImpactDto(
    val summary: String,
    val addedTasks: List<PlannedTaskDto> = emptyList()
)
