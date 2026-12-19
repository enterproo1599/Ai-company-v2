package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.AppDatabase
import com.example.data.room.dao.UsageBreakdownRow
import com.example.data.room.entity.AuditLogEntity
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn

data class AuditAndUsageUiState(
    val auditLogs: List<AuditLogEntity> = emptyList(),
    val totalSpendUsd: Double = 0.0,
    val totalTokens: Long = 0L,
    val byProject: List<UsageBreakdownRow> = emptyList(),
    val byProvider: List<UsageBreakdownRow> = emptyList(),
    val byEmployee: List<UsageBreakdownRow> = emptyList(),
    val projectNames: Map<String, String> = emptyMap(),
    val providerNames: Map<String, String> = emptyMap(),
    val employeeNames: Map<String, String> = emptyMap()
)

class AuditLogViewModel(
    database: AppDatabase
) : ViewModel() {

    val uiState: StateFlow<AuditAndUsageUiState> = combine(
        database.storageDao().observeAuditLogs(500),
        database.storageDao().observeTotalSpendUsd(),
        database.storageDao().observeTotalTokens(),
        database.storageDao().observeUsageByProject(),
        database.storageDao().observeUsageByProvider(),
        database.storageDao().observeUsageByEmployee(),
        database.projectDao().observeProjects(),
        database.providerDao().observeProviders(),
        database.organizationDao().observeEmployees()
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val logs = values[0] as List<AuditLogEntity>
        val total = values[1] as Double
        val totalToks = values[2] as Long
        @Suppress("UNCHECKED_CAST")
        val byProj = values[3] as List<UsageBreakdownRow>
        @Suppress("UNCHECKED_CAST")
        val byProv = values[4] as List<UsageBreakdownRow>
        @Suppress("UNCHECKED_CAST")
        val byEmp = values[5] as List<UsageBreakdownRow>
        @Suppress("UNCHECKED_CAST")
        val projects = values[6] as List<com.example.data.room.entity.ProjectEntity>
        @Suppress("UNCHECKED_CAST")
        val providers = values[7] as List<com.example.data.room.entity.ProviderEntity>
        @Suppress("UNCHECKED_CAST")
        val employees = values[8] as List<com.example.data.room.entity.EmployeeEntity>

        AuditAndUsageUiState(
            auditLogs = logs,
            totalSpendUsd = total,
            totalTokens = totalToks,
            byProject = byProj,
            byProvider = byProv,
            byEmployee = byEmp,
            projectNames = projects.associate { it.id to it.title },
            providerNames = providers.associate { it.id to it.name },
            employeeNames = employees.associate { it.id to it.name }
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AuditAndUsageUiState()
    )

    fun exportAuditLogText(): String = buildString {
        appendLine("timestamp,actor,action,detail")
        uiState.value.auditLogs.forEach { row ->
            val safeDetail = com.example.domain.engine.HookEngine.redactSecrets(row.detail)
                .replace("\"", "\"\"")
                .replace('\n', ' ')
            val safeAction = row.action.replace("\"", "\"\"")
            val safeActor = row.actor.replace("\"", "\"\"")
            appendLine("${row.createdAt},\"$safeActor\",\"$safeAction\",\"$safeDetail\"")
        }
    }
}
