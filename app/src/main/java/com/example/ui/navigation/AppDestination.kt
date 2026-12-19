package com.example.ui.navigation

import kotlinx.serialization.Serializable

/**
 * Type-safe Navigation Compose routes for the 5-tab Agent Cockpit (Phase H1)
 * plus preserved legacy routes redirected cleanly to their new tab hubs.
 */
sealed interface AppDestination {
    // --- Phase H1: 5 Primary Cockpit Tabs ---
    @Serializable
    data object Agent : AppDestination

    @Serializable
    data object Work : AppDestination

    @Serializable
    data object Team : AppDestination

    @Serializable
    data object Library : AppDestination

    @Serializable
    data object Runtime : AppDestination

    // --- Secondary & Inspector Routes ---
    @Serializable
    data object Settings : AppDestination

    @Serializable
    data object LearningInbox : AppDestination

    @Serializable
    data object RuntimeSetup : AppDestination

    @Serializable
    data object HermesServers : AppDestination

    @Serializable
    data object QualityLab : AppDestination

    @Serializable
    data class RunInspector(val runId: String) : AppDestination

    // --- Legacy routes preserved for deep links & backward compatibility ---
    @Serializable
    data object Command : AppDestination

    @Serializable
    data object Projects : AppDestination

    @Serializable
    data object Company : AppDestination

    @Serializable
    data object Meetings : AppDestination

    @Serializable
    data object Files : AppDestination

    @Serializable
    data object Operations : AppDestination

    @Serializable
    data object Skills : AppDestination

    @Serializable
    data object Automations : AppDestination

    @Serializable
    data object Playground : AppDestination

    @Serializable
    data class DepartmentDetail(val departmentId: String) : AppDestination

    @Serializable
    data class EmployeeProfile(val employeeId: String) : AppDestination

    @Serializable
    data class EmployeeDm(val employeeId: String) : AppDestination

    @Serializable
    data class TaskResult(val projectId: String, val taskId: String) : AppDestination

    @Serializable
    data class Delivery(val projectId: String) : AppDestination

    @Serializable
    data object AuditLog : AppDestination

    @Serializable
    data object Routing : AppDestination

    @Serializable
    data object Terminal : AppDestination
}
