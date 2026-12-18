package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.providers.ProviderCircuitBreaker
import com.example.data.providers.ProviderRateLimiter
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ProjectEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LiveRouteSnapshot
import com.example.domain.models.ProviderLoadSnapshot
import com.example.domain.models.ProviderType
import com.example.domain.models.RouteScopeKind
import com.example.domain.models.RoutingProfile
import com.example.domain.models.UndoRouteAction
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProjectRepository
import com.example.domain.repository.ProviderRepository
import com.example.domain.repository.ProviderWithDetails
import com.example.domain.usecases.ProviderRouter
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class RoutingBannerEvent(
    val message: String,
    val canUndo: Boolean = false
)

data class RoutingUiState(
    val liveSnapshot: LiveRouteSnapshot = LiveRouteSnapshot(),
    val enabledLlmProviders: List<ProviderWithDetails> = emptyList(),
    val departments: List<DepartmentEntity> = emptyList(),
    val activeEmployees: List<EmployeeEntity> = emptyList(),
    val projects: List<ProjectEntity> = emptyList(),
    val loadSnapshots: Map<String, ProviderLoadSnapshot> = emptyMap(),
    val undoAction: UndoRouteAction? = null,
    val recentRoutingAuditLogs: List<com.example.data.room.entity.AuditLogEntity> = emptyList()
)

class RoutingViewModel(
    private val providerRouter: ProviderRouter,
    providerRepository: ProviderRepository,
    organizationRepository: OrganizationRepository,
    projectRepository: ProjectRepository,
    private val circuitBreaker: ProviderCircuitBreaker,
    private val rateLimiter: ProviderRateLimiter,
    private val storageDao: com.example.data.room.dao.StorageDao? = null
) : ViewModel() {

    private val _events = MutableSharedFlow<RoutingBannerEvent>()
    val events = _events.asSharedFlow()

    init {
        viewModelScope.launch {
            providerRouter.syncSavedRateLimits()
        }
    }

    private val routingAuditFlow = storageDao?.observeAuditLogs(100)
        ?: kotlinx.coroutines.flow.flowOf(emptyList())

    val uiState: StateFlow<RoutingUiState> = combine(
        combine(
            providerRouter.observeLiveSnapshot(),
            providerRepository.observeProviders(),
            organizationRepository.observeDepartments(),
            organizationRepository.observeEmployees(),
            projectRepository.observeProjects()
        ) { snap, providers, depts, employees, projects ->
            RoutingBaseBundle(snap, providers, depts, employees, projects)
        },
        rateLimiter.observeLoadSnapshots(),
        providerRouter.undoAction,
        routingAuditFlow
    ) { base, loads, undo, auditLogs ->
        val filteredLogs = auditLogs.filter { log ->
            log.actor == "router" ||
                log.action.startsWith("ROUTE_") ||
                log.action.startsWith("ROUTING_") ||
                log.action.startsWith("KEY_") ||
                log.action.startsWith("CIRCUIT_") ||
                log.action.startsWith("RATE_LIMIT")
        }.take(25)
        RoutingUiState(
            liveSnapshot = base.snap,
            enabledLlmProviders = base.providers.filter {
                it.provider.enabled && it.provider.type != ProviderType.VIDEO_ENDPOINT
            },
            departments = base.depts,
            activeEmployees = base.employees.filter { it.status == EmployeeStatus.ACTIVE },
            projects = base.projects,
            loadSnapshots = loads,
            undoAction = undo,
            recentRoutingAuditLogs = filteredLogs
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = RoutingUiState()
    )

    private data class RoutingBaseBundle(
        val snap: LiveRouteSnapshot,
        val providers: List<ProviderWithDetails>,
        val depts: List<DepartmentEntity>,
        val employees: List<EmployeeEntity>,
        val projects: List<ProjectEntity>
    )

    fun setRoutingProfile(profile: RoutingProfile) {
        viewModelScope.launch {
            providerRouter.setRoutingProfile(profile)
            _events.emit(RoutingBannerEvent("Routing profile: ${profile.labelEn}"))
        }
    }

    fun switchDefault(providerId: String, modelId: String) {
        viewModelScope.launch {
            providerRouter.setDefaultRoute(providerId, modelId)
            _events.emit(RoutingBannerEvent("Default route switched to $modelId", canUndo = true))
        }
    }

    fun switchUtility(providerId: String, modelId: String) {
        viewModelScope.launch {
            providerRouter.setUtilityRoute(providerId, modelId)
            _events.emit(RoutingBannerEvent("Utility route switched to $modelId", canUndo = true))
        }
    }

    fun switchDepartment(departmentId: String, providerId: String, modelId: String) {
        viewModelScope.launch {
            providerRouter.setDepartmentRoute(departmentId, providerId, modelId)
            _events.emit(RoutingBannerEvent("Department override set to $modelId", canUndo = true))
        }
    }

    fun switchEmployee(employeeId: String, providerId: String, modelId: String) {
        viewModelScope.launch {
            providerRouter.setEmployeeRoute(employeeId, providerId, modelId)
            _events.emit(RoutingBannerEvent("Specialist override set to $modelId", canUndo = true))
        }
    }

    fun switchProject(projectId: String, providerId: String, modelId: String) {
        viewModelScope.launch {
            providerRouter.setProjectRoute(projectId, providerId, modelId)
            _events.emit(RoutingBannerEvent("Project override set to $modelId", canUndo = true))
        }
    }

    fun applyToAllActiveEmployees(providerId: String, modelId: String) {
        viewModelScope.launch {
            val count = providerRouter.applyToAllActiveEmployees(providerId, modelId)
            _events.emit(
                RoutingBannerEvent(
                    message = "Applied $modelId to $count active specialists",
                    canUndo = count > 0
                )
            )
        }
    }

    fun applyToDepartmentEmployees(departmentId: String, providerId: String, modelId: String) {
        viewModelScope.launch {
            val count = providerRouter.applyToDepartmentEmployees(departmentId, providerId, modelId)
            _events.emit(
                RoutingBannerEvent(
                    message = "Applied $modelId to department ($count specialists)",
                    canUndo = true
                )
            )
        }
    }

    fun clearScopeOverride(kind: RouteScopeKind, scopeId: String) {
        viewModelScope.launch {
            providerRouter.clearScopeOverride(kind, scopeId)
            _events.emit(RoutingBannerEvent("Scope override cleared", canUndo = true))
        }
    }

    fun resetAllOverrides() {
        viewModelScope.launch {
            val cleared = providerRouter.resetAllOverrides()
            _events.emit(
                RoutingBannerEvent(
                    message = "Reset $cleared scope overrides",
                    canUndo = cleared > 0
                )
            )
        }
    }

    fun undoLastSwitch() {
        viewModelScope.launch {
            providerRouter.undoLastSwitch().onSuccess { msg ->
                _events.emit(RoutingBannerEvent(msg, canUndo = false))
            }
        }
    }

    fun resetCircuitBreaker(providerId: String) {
        circuitBreaker.reset(providerId)
        viewModelScope.launch {
            _events.emit(RoutingBannerEvent("Circuit breaker reset for $providerId"))
        }
    }

    fun resetAllCircuits() {
        circuitBreaker.resetAll()
        viewModelScope.launch {
            _events.emit(RoutingBannerEvent("All provider circuit breakers reset"))
        }
    }

    fun saveRateLimit(providerId: String, maxConcurrent: Int, minIntervalMs: Long) {
        viewModelScope.launch {
            providerRouter.saveProviderRateLimit(providerId, maxConcurrent, minIntervalMs)
            _events.emit(RoutingBannerEvent("Updated rate limits for $providerId"))
        }
    }
}
