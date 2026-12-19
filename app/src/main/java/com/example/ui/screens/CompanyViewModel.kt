package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.AppDatabase
import com.example.data.room.dao.UsageBreakdownRow
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.ProviderType
import com.example.domain.models.RolePromptBuilder
import com.example.domain.models.TaskStatus
import com.example.domain.repository.ModelSelection
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProviderRepository
import com.example.domain.repository.ProviderWithDetails
import com.example.ui.components.ScreenUiState
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

data class EmployeeWorkloadStats(
    val activeTasks: Int = 0,
    val completedTasks: Int = 0,
    val avgReviewScore: Double? = null,
    val totalSpendUsd: Double = 0.0,
    val totalTokens: Long = 0L,
    val rewardProfile: com.example.domain.engine.EmployeeRewardProfile? = null
)

data class CompanyContentData(
    val departments: List<DepartmentEntity>,
    val employees: List<EmployeeEntity>,
    val handbook: String,
    val llmProviders: List<ProviderWithDetails>,
    val defaultModel: ModelSelection,
    val workloadStatsByEmployee: Map<String, EmployeeWorkloadStats> = emptyMap()
) {
    val activeCount: Int get() = employees.count { it.status == EmployeeStatus.ACTIVE }
    val dormantCount: Int get() = employees.count { it.status == EmployeeStatus.DORMANT }
    val firedCount: Int get() = employees.count { it.status == EmployeeStatus.FIRED }
}

class CompanyViewModel(
    private val organizationRepository: OrganizationRepository,
    private val providerRepository: ProviderRepository,
    private val database: AppDatabase? = null
) : ViewModel() {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val loadError = MutableStateFlow<String?>(null)
    private val seeded = MutableStateFlow(false)
    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()

    private val tasksFlow = database?.projectDao()?.observeAllTasks() ?: flowOf(emptyList())
    private val reviewsFlow = database?.collaborationDao()?.observeAllReviews() ?: flowOf(emptyList())
    private val usageByEmpFlow = database?.storageDao()?.observeUsageByEmployee() ?: flowOf(emptyList())
    private val rewardSettingsFlow = database?.storageDao()?.observeSettingsByPrefix(
        com.example.domain.engine.EmployeeRewardManager.KEY_PREFIX
    ) ?: flowOf(emptyList())

    private val statsFlow = combine(
        tasksFlow,
        reviewsFlow,
        usageByEmpFlow,
        rewardSettingsFlow
    ) { tasks, reviews, usageRows, rewardSettings ->
        val taskOwnerById = tasks.mapNotNull { t -> t.ownerId?.let { owner -> t.id to owner } }.toMap()
        val reviewsByOwner = reviews
            .mapNotNull { rev -> taskOwnerById[rev.taskId]?.let { owner -> owner to rev.average } }
            .groupBy({ it.first }, { it.second })
        val spendByEmployee = usageRows
            .mapNotNull { row -> row.groupId?.let { empId -> empId to row.totalCostUsd } }
            .toMap()
        val tokensByEmployee = usageRows
            .mapNotNull { row -> row.groupId?.let { empId -> empId to (row.totalInTokens + row.totalOutTokens) } }
            .toMap()
        val rewardsByEmployee = rewardSettings.mapNotNull { setting ->
            val empId = setting.key.removePrefix(com.example.domain.engine.EmployeeRewardManager.KEY_PREFIX)
            val parsed = runCatching {
                json.decodeFromString<com.example.domain.engine.EmployeeRewardProfile>(setting.value)
            }.getOrNull()
            parsed?.let { empId to it }
        }.toMap()
        val tasksByOwner = tasks
            .mapNotNull { t -> t.ownerId?.let { owner -> owner to t } }
            .groupBy({ it.first }, { it.second })

        val allIds = (tasksByOwner.keys + reviewsByOwner.keys + spendByEmployee.keys + rewardsByEmployee.keys).toSet()
        allIds.associateWith { empId ->
            val owned = tasksByOwner[empId].orEmpty()
            val active = owned.count { it.status != TaskStatus.Done }
            val completed = owned.count { it.status == TaskStatus.Done }
            val scores = reviewsByOwner[empId].orEmpty()
            val avgScore = if (scores.isNotEmpty()) scores.average() else null
            val spend = spendByEmployee[empId] ?: 0.0
            val tokens = tokensByEmployee[empId] ?: 0L
            EmployeeWorkloadStats(
                activeTasks = active,
                completedTasks = completed,
                avgReviewScore = avgScore,
                totalSpendUsd = spend,
                totalTokens = tokens,
                rewardProfile = rewardsByEmployee[empId]
            )
        }
    }

    val uiState: StateFlow<ScreenUiState<CompanyContentData>> = combine(
        organizationRepository.observeDepartments(),
        organizationRepository.observeEmployees(),
        organizationRepository.observeCompanyHandbook(),
        providerRepository.observeProviders(),
        providerRepository.observeDefaultModel(),
        seeded,
        loadError,
        statsFlow
    ) { values ->
        @Suppress("UNCHECKED_CAST")
        val departments = values[0] as List<DepartmentEntity>
        @Suppress("UNCHECKED_CAST")
        val employees = values[1] as List<EmployeeEntity>
        val handbook = values[2] as String
        @Suppress("UNCHECKED_CAST")
        val providers = values[3] as List<ProviderWithDetails>
        val defaultModel = values[4] as ModelSelection
        val isSeeded = values[5] as Boolean
        val err = values[6] as String?
        @Suppress("UNCHECKED_CAST")
        val workloadMap = values[7] as Map<String, EmployeeWorkloadStats>

        when {
            err != null -> ScreenUiState.Error(err)
            !isSeeded && departments.isEmpty() -> ScreenUiState.Loading
            departments.isEmpty() -> ScreenUiState.Empty(
                title = "No departments",
                subtitle = "Retry to initialize the organization."
            )
            else -> ScreenUiState.Content(
                CompanyContentData(
                    departments = departments,
                    employees = employees,
                    handbook = handbook,
                    llmProviders = providers.filter {
                        it.provider.enabled && it.provider.type != ProviderType.VIDEO_ENDPOINT
                    },
                    defaultModel = defaultModel,
                    workloadStatsByEmployee = workloadMap
                )
            )
        }
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = ScreenUiState.Loading
    )

    init {
        ensureSeeded()
    }

    fun ensureSeeded() {
        viewModelScope.launch {
            loadError.value = null
            runCatching { organizationRepository.ensureSeeded() }
                .onSuccess { seeded.value = true }
                .onFailure { ex -> loadError.value = ex.message ?: "Failed to load company data" }
        }
    }

    fun observeEmployeeMemories(employeeId: String) =
        organizationRepository.observeEmployeeMemories(employeeId)

    fun saveEmployee(
        existing: EmployeeEntity?,
        departmentId: String,
        managerId: String?,
        name: String,
        nameAr: String,
        title: String,
        titleAr: String,
        bio: String,
        experienceYears: Int,
        expertiseList: List<String>,
        personality: String,
        commStyle: String,
        authority: String,
        allowedTools: List<String>,
        providerId: String?,
        modelId: String?,
        fallbackProviderId: String?,
        fallbackModelId: String?,
        temperature: Double,
        rolePrompt: String,
        status: EmployeeStatus
    ) {
        viewModelScope.launch {
            val isNew = existing == null
            val deptName = (uiState.value as? ScreenUiState.Content)?.data?.departments
                ?.firstOrNull { it.id == departmentId }?.name ?: departmentId
            val cleanExpertise = expertiseList.map { it.trim() }.filter { it.isNotEmpty() }
            val finalPrompt = rolePrompt.trim().ifEmpty {
                RolePromptBuilder.buildAppendixBPrompt(
                    name = name.trim(),
                    title = title.trim(),
                    departmentName = deptName,
                    managerTitle = "Department Manager",
                    seniority = "Specialist",
                    expertiseWithStandards = cleanExpertise.ifEmpty { listOf("Domain analysis and evidence-backed delivery") },
                    decideAlone = authority.ifBlank { "Task execution within assigned scope" },
                    needsApproval = "Plan changes, external actions, and budget overrides",
                    mustEscalate = "Out-of-scope requests, blockers, or repeated review rework",
                    allowedTools = allowedTools,
                    boundaries = "Work strictly within $title responsibilities.",
                    commStyle = commStyle.ifBlank { "Concise, structured, and evidence-backed." }
                )
            }
            val entity = EmployeeEntity(
                id = existing?.id ?: "emp_${UUID.randomUUID().toString().take(8)}",
                departmentId = departmentId,
                managerId = managerId?.takeIf { it.isNotBlank() },
                name = name.trim(),
                nameAr = nameAr.trim().ifBlank { name.trim() },
                avatarSeed = existing?.avatarSeed ?: name.trim().lowercase().replace(" ", "_"),
                title = title.trim(),
                titleAr = titleAr.trim().ifBlank { title.trim() },
                bio = bio.trim(),
                experienceYears = experienceYears.coerceIn(0, 60),
                expertiseJson = json.encodeToString(cleanExpertise),
                personality = personality.trim(),
                commStyle = commStyle.trim(),
                authority = authority.trim(),
                allowedToolsJson = json.encodeToString(allowedTools),
                providerId = providerId?.takeIf { it.isNotBlank() },
                modelId = modelId?.takeIf { it.isNotBlank() },
                fallbackProviderId = fallbackProviderId?.takeIf { it.isNotBlank() },
                fallbackModelId = fallbackModelId?.takeIf { it.isNotBlank() },
                temperature = temperature.coerceIn(0.0, 2.0),
                rolePrompt = finalPrompt,
                status = status
            )
            val result = organizationRepository.saveEmployee(entity, isNew = isNew)
            result.onSuccess {
                _events.emit(if (isNew) "Hired ${entity.name}" else "Saved ${entity.name}")
            }.onFailure { ex ->
                _events.emit(ex.message ?: "Failed to save employee")
            }
        }
    }

    fun setEmployeeStatus(employeeId: String, status: EmployeeStatus) {
        viewModelScope.launch {
            organizationRepository.setEmployeeStatus(employeeId, status)
                .onSuccess { _events.emit("Updated status -> ${status.name}") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to update status") }
        }
    }

    fun moveEmployee(employeeId: String, targetDepartmentId: String, newManagerId: String?) {
        viewModelScope.launch {
            organizationRepository.moveEmployee(employeeId, targetDepartmentId, newManagerId)
                .onSuccess { _events.emit("Moved specialist") }
                .onFailure { ex -> _events.emit(ex.message ?: "Move failed") }
        }
    }

    fun setHermesTrusted(employeeId: String, trusted: Boolean) {
        viewModelScope.launch {
            val current = (uiState.value as? ScreenUiState.Content)?.data?.employees
                ?.firstOrNull { it.id == employeeId } ?: return@launch
            organizationRepository.saveEmployee(current.copy(hermesTrusted = trusted), isNew = false)
                .onSuccess { _events.emit(if (trusted) "Trusted for Hermes" else "Hermes trust revoked") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to update Hermes trust") }
        }
    }

    fun saveDepartment(department: DepartmentEntity) {
        viewModelScope.launch {
            organizationRepository.saveDepartment(department)
                .onSuccess { _events.emit("Saved ${department.name}") }
                .onFailure { ex -> _events.emit(ex.message ?: "Save department failed") }
        }
    }

    fun mergeDepartments(sourceDepartmentId: String, targetDepartmentId: String) {
        viewModelScope.launch {
            organizationRepository.mergeDepartments(sourceDepartmentId, targetDepartmentId)
                .onSuccess { _events.emit("Departments merged") }
                .onFailure { ex -> _events.emit(ex.message ?: "Merge failed") }
        }
    }

    fun saveHandbook(content: String) {
        viewModelScope.launch {
            organizationRepository.saveCompanyHandbook(content)
            _events.emit("Company Handbook saved")
        }
    }

    fun resetHandbook() {
        viewModelScope.launch {
            organizationRepository.resetCompanyHandbook()
            _events.emit("Company Handbook reset to default")
        }
    }
}
