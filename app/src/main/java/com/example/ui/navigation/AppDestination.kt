package com.example.ui.navigation

import kotlinx.serialization.Serializable

/**
 * Type-safe Navigation Compose routes for the 6 top-level destinations and sub-routes.
 */
sealed interface AppDestination {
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
    data object Settings : AppDestination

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
