package com.example.domain.usecases

import com.example.data.providers.ModelPricingCatalog
import com.example.data.providers.ProviderCircuitBreaker
import com.example.data.providers.ProviderRateLimiter
import com.example.data.room.dao.OrganizationDao
import com.example.data.room.dao.ProjectDao
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.CircuitStatus
import com.example.domain.models.EmployeeModelConfig
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LiveRouteSnapshot
import com.example.domain.models.ModelRoute
import com.example.domain.models.ProviderRateLimitSettings
import com.example.domain.models.ProviderType
import com.example.domain.models.ResolvedEmployeeRoutes
import com.example.domain.models.RouteCandidate
import com.example.domain.models.RouteScopeKind
import com.example.domain.models.RoutingProfile
import com.example.domain.models.RoutingRequest
import com.example.domain.models.ScopeRouteOverride
import com.example.domain.models.UndoRouteAction
import com.example.domain.repository.ProviderRepository
import com.example.domain.repository.ProviderWithDetails
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import java.util.UUID

/**
 * Intelligent multi-provider router integrating:
 * - Hierarchical scope overrides (Task -> Project -> Employee -> Department -> Utility/Default)
 * - Per-provider CircuitBreaker health & cooldown filtering
 * - RateLimiter headroom & 429 burst avoidance
 * - Routing profiles (Balanced, Quality First, Cost Saver, Speed / Local)
 * - Atomic single/bulk live switching with Undo snapshots
 */
class ProviderRouter(
    private val providerRepository: ProviderRepository,
    private val organizationDao: OrganizationDao,
    private val storageDao: StorageDao,
    val circuitBreaker: ProviderCircuitBreaker,
    val rateLimiter: ProviderRateLimiter,
    private val projectDao: ProjectDao? = null
) {
    companion object {
        const val KEY_ROUTING_PROFILE = "routing_profile"
        const val KEY_ROUTE_OVERRIDE_PREFIX = "route_override_"
        const val KEY_DEPT_ROUTE_PREFIX = "route_override_dept_"
        const val KEY_PROJECT_ROUTE_PREFIX = "route_override_project_"
        const val KEY_TASK_ROUTE_PREFIX = "route_override_task_"
        const val KEY_RATE_LIMIT_PREFIX = "provider_rate_limit_"

        fun encodeRoute(providerId: String, modelId: String): String =
            "${providerId.trim()}|${modelId.trim()}"

        fun decodeRoute(raw: String?): ModelRoute? {
            if (raw.isNullOrBlank()) return null
            val idx = raw.indexOf('|')
            if (idx <= 0 || idx >= raw.length - 1) return null
            val pid = raw.substring(0, idx).trim()
            val mid = raw.substring(idx + 1).trim()
            return if (pid.isNotEmpty() && mid.isNotEmpty()) ModelRoute(pid, mid) else null
        }

        fun encodeRateLimit(settings: ProviderRateLimitSettings): String =
            "${settings.maxConcurrent.coerceIn(1, 16)}|${settings.minIntervalMs.coerceIn(0L, 10_000L)}"

        fun decodeRateLimit(raw: String?): ProviderRateLimitSettings? {
            if (raw.isNullOrBlank()) return null
            val parts = raw.split('|')
            if (parts.size != 2) return null
            val conc = parts[0].toIntOrNull()?.coerceIn(1, 16) ?: return null
            val interval = parts[1].toLongOrNull()?.coerceIn(0L, 10_000L) ?: return null
            return ProviderRateLimitSettings(conc, interval)
        }
    }

    private val _undoAction = MutableStateFlow<UndoRouteAction?>(null)
    val undoAction = _undoAction.asStateFlow()

    /**
     * Optional hook populated by Continuous Learning in Phase 5 to add bounded route score biases.
     */
    @Volatile
    var learnedBonusLookup: (suspend (RoutingRequest, ModelRoute) -> Double)? = null

    fun observeRoutingProfile(): Flow<RoutingProfile> =
        storageDao.observeSetting(KEY_ROUTING_PROFILE).map { RoutingProfile.fromId(it) }

    suspend fun getRoutingProfile(): RoutingProfile =
        RoutingProfile.fromId(storageDao.getSetting(KEY_ROUTING_PROFILE))

    suspend fun setRoutingProfile(profile: RoutingProfile) {
        storageDao.putSetting(SettingEntity(KEY_ROUTING_PROFILE, profile.id))
        logAudit("ROUTING_PROFILE_CHANGED", "Active routing profile set to ${profile.labelEn}")
    }

    suspend fun syncSavedRateLimits() {
        val entries = storageDao.getSettingsByPrefix(KEY_RATE_LIMIT_PREFIX)
        entries.forEach { setting ->
            val provId = setting.key.removePrefix(KEY_RATE_LIMIT_PREFIX)
            val parsed = decodeRateLimit(setting.value)
            if (provId.isNotBlank() && parsed != null) {
                rateLimiter.configureProvider(provId, parsed.maxConcurrent, parsed.minIntervalMs)
            }
        }
    }

    suspend fun saveProviderRateLimit(
        providerId: String,
        maxConcurrent: Int,
        minIntervalMs: Long
    ) {
        val clean = ProviderRateLimitSettings(
            maxConcurrent = maxConcurrent.coerceIn(1, 16),
            minIntervalMs = minIntervalMs.coerceIn(0L, 10_000L)
        )
        rateLimiter.configureProvider(providerId, clean.maxConcurrent, clean.minIntervalMs)
        storageDao.putSetting(SettingEntity("$KEY_RATE_LIMIT_PREFIX$providerId", encodeRateLimit(clean)))
        logAudit(
            "RATE_LIMIT_UPDATED",
            "Provider $providerId rate limits: maxConcurrent=${clean.maxConcurrent}, minInterval=${clean.minIntervalMs}ms"
        )
    }

    suspend fun setDefaultRoute(providerId: String, modelId: String) {
        val prevDefault = getCurrentDefaultRoute()
        val prevUtil = getCurrentUtilityRoute()
        _undoAction.value = UndoRouteAction(
            description = "Switch Default to $modelId",
            previousDefault = prevDefault,
            previousUtility = prevUtil
        )
        providerRepository.setDefaultModel(providerId, modelId)
        logAudit("ROUTE_SWITCH_DEFAULT", "Company default -> $providerId:$modelId")
    }

    suspend fun setUtilityRoute(providerId: String, modelId: String) {
        val prevDefault = getCurrentDefaultRoute()
        val prevUtil = getCurrentUtilityRoute()
        _undoAction.value = UndoRouteAction(
            description = "Switch Utility to $modelId",
            previousDefault = prevDefault,
            previousUtility = prevUtil
        )
        providerRepository.setUtilityModel(providerId, modelId)
        logAudit("ROUTE_SWITCH_UTILITY", "Utility route -> $providerId:$modelId")
    }

    suspend fun setDepartmentRoute(departmentId: String, providerId: String, modelId: String) {
        val key = "$KEY_DEPT_ROUTE_PREFIX$departmentId"
        val prev = storageDao.getSetting(key)
        _undoAction.value = UndoRouteAction(
            description = "Switch Department $departmentId to $modelId",
            previousDefault = getCurrentDefaultRoute(),
            previousUtility = getCurrentUtilityRoute(),
            previousSettingPairs = mapOf(key to prev)
        )
        storageDao.putSetting(SettingEntity(key, encodeRoute(providerId, modelId)))
        logAudit("ROUTE_SWITCH_DEPT", "Department $departmentId -> $providerId:$modelId")
    }

    suspend fun setProjectRoute(projectId: String, providerId: String, modelId: String) {
        val key = "$KEY_PROJECT_ROUTE_PREFIX$projectId"
        val prev = storageDao.getSetting(key)
        _undoAction.value = UndoRouteAction(
            description = "Switch Project $projectId to $modelId",
            previousDefault = getCurrentDefaultRoute(),
            previousUtility = getCurrentUtilityRoute(),
            previousSettingPairs = mapOf(key to prev)
        )
        storageDao.putSetting(SettingEntity(key, encodeRoute(providerId, modelId)))
        logAudit("ROUTE_SWITCH_PROJECT", "Project $projectId -> $providerId:$modelId")
    }

    suspend fun setTaskRoute(taskId: String, providerId: String, modelId: String) {
        val key = "$KEY_TASK_ROUTE_PREFIX$taskId"
        val prev = storageDao.getSetting(key)
        _undoAction.value = UndoRouteAction(
            description = "Switch Task $taskId to $modelId",
            previousDefault = getCurrentDefaultRoute(),
            previousUtility = getCurrentUtilityRoute(),
            previousSettingPairs = mapOf(key to prev)
        )
        storageDao.putSetting(SettingEntity(key, encodeRoute(providerId, modelId)))
        logAudit("ROUTE_SWITCH_TASK", "Task $taskId -> $providerId:$modelId")
    }

    suspend fun setEmployeeRoute(employeeId: String, providerId: String, modelId: String) {
        val emp = organizationDao.getEmployee(employeeId) ?: return
        val prevMap = mapOf(
            emp.id to EmployeeModelConfig(
                providerId = emp.providerId,
                modelId = emp.modelId,
                fallbackProviderId = emp.fallbackProviderId,
                fallbackModelId = emp.fallbackModelId,
                temperature = emp.temperature
            )
        )
        _undoAction.value = UndoRouteAction(
            description = "Switch ${emp.name} to $modelId",
            previousDefault = getCurrentDefaultRoute(),
            previousUtility = getCurrentUtilityRoute(),
            previousEmployeeConfigs = prevMap
        )
        organizationDao.updateEmployeeModelConfig(
            employeeId = emp.id,
            providerId = providerId,
            modelId = modelId,
            fallbackProviderId = emp.fallbackProviderId,
            fallbackModelId = emp.fallbackModelId,
            temperature = emp.temperature
        )
        logAudit("ROUTE_SWITCH_EMPLOYEE", "${emp.name} (${emp.id}) -> $providerId:$modelId")
    }

    suspend fun clearEmployeeRoute(employeeId: String) {
        val emp = organizationDao.getEmployee(employeeId) ?: return
        val prevMap = mapOf(
            emp.id to EmployeeModelConfig(
                providerId = emp.providerId,
                modelId = emp.modelId,
                fallbackProviderId = emp.fallbackProviderId,
                fallbackModelId = emp.fallbackModelId,
                temperature = emp.temperature
            )
        )
        _undoAction.value = UndoRouteAction(
            description = "Clear ${emp.name} override",
            previousDefault = getCurrentDefaultRoute(),
            previousUtility = getCurrentUtilityRoute(),
            previousEmployeeConfigs = prevMap
        )
        organizationDao.updateEmployeeModelConfig(
            employeeId = emp.id,
            providerId = null,
            modelId = null,
            fallbackProviderId = emp.fallbackProviderId,
            fallbackModelId = emp.fallbackModelId,
            temperature = emp.temperature
        )
    }

    suspend fun applyToAllActiveEmployees(providerId: String, modelId: String): Int {
        val activeEmployees = organizationDao.getAllEmployees().filter { it.status == EmployeeStatus.ACTIVE }
        if (activeEmployees.isEmpty()) return 0

        val prevConfigs = activeEmployees.associate { emp ->
            emp.id to EmployeeModelConfig(
                providerId = emp.providerId,
                modelId = emp.modelId,
                fallbackProviderId = emp.fallbackProviderId,
                fallbackModelId = emp.fallbackModelId,
                temperature = emp.temperature
            )
        }
        _undoAction.value = UndoRouteAction(
            description = "Apply $modelId to ${activeEmployees.size} active specialists",
            previousDefault = getCurrentDefaultRoute(),
            previousUtility = getCurrentUtilityRoute(),
            previousEmployeeConfigs = prevConfigs
        )
        activeEmployees.forEach { emp ->
            organizationDao.updateEmployeeModelConfig(
                employeeId = emp.id,
                providerId = providerId,
                modelId = modelId,
                fallbackProviderId = emp.fallbackProviderId,
                fallbackModelId = emp.fallbackModelId,
                temperature = emp.temperature
            )
        }
        logAudit("ROUTE_BULK_ALL_EMPLOYEES", "Applied $providerId:$modelId to ${activeEmployees.size} active specialists")
        return activeEmployees.size
    }

    suspend fun applyToDepartmentEmployees(departmentId: String, providerId: String, modelId: String): Int {
        val deptEmployees = organizationDao.getEmployeesForDepartment(departmentId)
            .filter { it.status == EmployeeStatus.ACTIVE }
        val deptKey = "$KEY_DEPT_ROUTE_PREFIX$departmentId"
        val prevDeptSetting = storageDao.getSetting(deptKey)
        val prevConfigs = deptEmployees.associate { emp ->
            emp.id to EmployeeModelConfig(
                providerId = emp.providerId,
                modelId = emp.modelId,
                fallbackProviderId = emp.fallbackProviderId,
                fallbackModelId = emp.fallbackModelId,
                temperature = emp.temperature
            )
        }
        _undoAction.value = UndoRouteAction(
            description = "Apply $modelId to department $departmentId",
            previousDefault = getCurrentDefaultRoute(),
            previousUtility = getCurrentUtilityRoute(),
            previousSettingPairs = mapOf(deptKey to prevDeptSetting),
            previousEmployeeConfigs = prevConfigs
        )
        storageDao.putSetting(SettingEntity(deptKey, encodeRoute(providerId, modelId)))
        deptEmployees.forEach { emp ->
            organizationDao.updateEmployeeModelConfig(
                employeeId = emp.id,
                providerId = providerId,
                modelId = modelId,
                fallbackProviderId = emp.fallbackProviderId,
                fallbackModelId = emp.fallbackModelId,
                temperature = emp.temperature
            )
        }
        logAudit("ROUTE_BULK_DEPARTMENT", "Applied $providerId:$modelId to dept $departmentId (${deptEmployees.size} specialists)")
        return deptEmployees.size
    }

    suspend fun clearScopeOverride(kind: RouteScopeKind, scopeId: String) {
        when (kind) {
            RouteScopeKind.DEPARTMENT -> {
                val key = "$KEY_DEPT_ROUTE_PREFIX$scopeId"
                val prev = storageDao.getSetting(key)
                _undoAction.value = UndoRouteAction(
                    description = "Clear department override",
                    previousDefault = getCurrentDefaultRoute(),
                    previousUtility = getCurrentUtilityRoute(),
                    previousSettingPairs = mapOf(key to prev)
                )
                storageDao.deleteSetting(key)
            }
            RouteScopeKind.PROJECT -> {
                val key = "$KEY_PROJECT_ROUTE_PREFIX$scopeId"
                val prev = storageDao.getSetting(key)
                _undoAction.value = UndoRouteAction(
                    description = "Clear project override",
                    previousDefault = getCurrentDefaultRoute(),
                    previousUtility = getCurrentUtilityRoute(),
                    previousSettingPairs = mapOf(key to prev)
                )
                storageDao.deleteSetting(key)
            }
            RouteScopeKind.TASK -> {
                val key = "$KEY_TASK_ROUTE_PREFIX$scopeId"
                val prev = storageDao.getSetting(key)
                _undoAction.value = UndoRouteAction(
                    description = "Clear task override",
                    previousDefault = getCurrentDefaultRoute(),
                    previousUtility = getCurrentUtilityRoute(),
                    previousSettingPairs = mapOf(key to prev)
                )
                storageDao.deleteSetting(key)
            }
            RouteScopeKind.EMPLOYEE -> clearEmployeeRoute(scopeId)
            RouteScopeKind.COMPANY_DEFAULT,
            RouteScopeKind.UTILITY -> Unit
        }
    }

    suspend fun resetAllOverrides(): Int {
        val overrideSettings = storageDao.getSettingsByPrefix(KEY_ROUTE_OVERRIDE_PREFIX)
        val employeesWithOverrides = organizationDao.getAllEmployees().filter {
            !it.providerId.isNullOrBlank() || !it.modelId.isNullOrBlank()
        }
        val prevSettings = overrideSettings.associate { it.key to it.value }
        val prevEmpConfigs = employeesWithOverrides.associate { emp ->
            emp.id to EmployeeModelConfig(
                providerId = emp.providerId,
                modelId = emp.modelId,
                fallbackProviderId = emp.fallbackProviderId,
                fallbackModelId = emp.fallbackModelId,
                temperature = emp.temperature
            )
        }
        _undoAction.value = UndoRouteAction(
            description = "Reset all scope overrides",
            previousDefault = getCurrentDefaultRoute(),
            previousUtility = getCurrentUtilityRoute(),
            previousSettingPairs = prevSettings,
            previousEmployeeConfigs = prevEmpConfigs
        )
        storageDao.deleteSettingsByPrefix(KEY_ROUTE_OVERRIDE_PREFIX)
        employeesWithOverrides.forEach { emp ->
            organizationDao.updateEmployeeModelConfig(
                employeeId = emp.id,
                providerId = null,
                modelId = null,
                fallbackProviderId = emp.fallbackProviderId,
                fallbackModelId = emp.fallbackModelId,
                temperature = emp.temperature
            )
        }
        val cleared = overrideSettings.size + employeesWithOverrides.size
        logAudit("ROUTE_OVERRIDES_RESET", "Cleared $cleared scope overrides across projects, departments, and specialists.")
        return cleared
    }

    suspend fun undoLastSwitch(): Result<String> = runCatching {
        val action = _undoAction.value
            ?: throw IllegalStateException("No recent route switch available to undo.")
        action.previousDefault?.let { providerRepository.setDefaultModel(it.providerId, it.modelId) }
        action.previousUtility?.let { providerRepository.setUtilityModel(it.providerId, it.modelId) }
        action.previousSettingPairs.forEach { (key, value) ->
            if (value == null) storageDao.deleteSetting(key) else storageDao.putSetting(SettingEntity(key, value))
        }
        action.previousEmployeeConfigs.forEach { (empId, cfg) ->
            organizationDao.updateEmployeeModelConfig(
                employeeId = empId,
                providerId = cfg.providerId,
                modelId = cfg.modelId,
                fallbackProviderId = cfg.fallbackProviderId,
                fallbackModelId = cfg.fallbackModelId,
                temperature = cfg.temperature
            )
        }
        _undoAction.value = null
        logAudit("ROUTE_SWITCH_UNDONE", "Reverted: ${action.description}")
        "Reverted: ${action.description}"
    }

    fun observeLiveSnapshot(): Flow<LiveRouteSnapshot> {
        val projectsFlow = projectDao?.observeProjects() ?: kotlinx.coroutines.flow.flowOf(emptyList())
        return combine(
            providerRepository.observeProviders(),
            providerRepository.observeDefaultModel(),
            providerRepository.observeUtilityModel(),
            observeRoutingProfile(),
            circuitBreaker.observeStates(),
            storageDao.observeSettingsByPrefix(KEY_ROUTE_OVERRIDE_PREFIX),
            organizationDao.observeEmployees(),
            organizationDao.observeDepartments(),
            projectsFlow
        ) { arr ->
            @Suppress("UNCHECKED_CAST")
            val providers = arr[0] as List<ProviderWithDetails>
            val defaultSel = arr[1] as com.example.domain.repository.ModelSelection
            val utilSel = arr[2] as com.example.domain.repository.ModelSelection
            val profile = arr[3] as RoutingProfile
            @Suppress("UNCHECKED_CAST")
            val circuits = arr[4] as Map<String, com.example.domain.models.ProviderCircuitState>
            @Suppress("UNCHECKED_CAST")
            val overrideSettings = arr[5] as List<SettingEntity>
            @Suppress("UNCHECKED_CAST")
            val employees = arr[6] as List<com.example.data.room.entity.EmployeeEntity>
            @Suppress("UNCHECKED_CAST")
            val departments = arr[7] as List<com.example.data.room.entity.DepartmentEntity>
            @Suppress("UNCHECKED_CAST")
            val projects = arr[8] as List<com.example.data.room.entity.ProjectEntity>

            val providersById = providers.associateBy { it.provider.id }
            val deptsById = departments.associateBy { it.id }
            val projectsById = projects.associateBy { it.id }

            val overrides = mutableListOf<ScopeRouteOverride>()
            overrideSettings.forEach { setting ->
                val route = decodeRoute(setting.value) ?: return@forEach
                when {
                    setting.key.startsWith(KEY_DEPT_ROUTE_PREFIX) -> {
                        val id = setting.key.removePrefix(KEY_DEPT_ROUTE_PREFIX)
                        overrides.add(
                            ScopeRouteOverride(
                                kind = RouteScopeKind.DEPARTMENT,
                                scopeId = id,
                                label = "Dept: ${deptsById[id]?.name ?: id}",
                                providerId = route.providerId,
                                modelId = route.modelId
                            )
                        )
                    }
                    setting.key.startsWith(KEY_PROJECT_ROUTE_PREFIX) -> {
                        val id = setting.key.removePrefix(KEY_PROJECT_ROUTE_PREFIX)
                        overrides.add(
                            ScopeRouteOverride(
                                kind = RouteScopeKind.PROJECT,
                                scopeId = id,
                                label = "Project: ${projectsById[id]?.title ?: id}",
                                providerId = route.providerId,
                                modelId = route.modelId
                            )
                        )
                    }
                    setting.key.startsWith(KEY_TASK_ROUTE_PREFIX) -> {
                        val id = setting.key.removePrefix(KEY_TASK_ROUTE_PREFIX)
                        overrides.add(
                            ScopeRouteOverride(
                                kind = RouteScopeKind.TASK,
                                scopeId = id,
                                label = "Task: $id",
                                providerId = route.providerId,
                                modelId = route.modelId
                            )
                        )
                    }
                }
            }
            employees.forEach { emp ->
                val pid = emp.providerId
                val mid = emp.modelId
                if (!pid.isNullOrBlank() && !mid.isNullOrBlank()) {
                    overrides.add(
                        ScopeRouteOverride(
                            kind = RouteScopeKind.EMPLOYEE,
                            scopeId = emp.id,
                            label = emp.name,
                            providerId = pid,
                            modelId = mid
                        )
                    )
                }
            }

            val defRoute = if (!defaultSel.providerId.isNullOrBlank() && !defaultSel.modelId.isNullOrBlank()) {
                ModelRoute(defaultSel.providerId, defaultSel.modelId)
            } else null
            val utilRoute = if (!utilSel.providerId.isNullOrBlank() && !utilSel.modelId.isNullOrBlank()) {
                ModelRoute(utilSel.providerId, utilSel.modelId)
            } else null

            val openCount = circuits.values.count { it.status == CircuitStatus.OPEN }
            LiveRouteSnapshot(
                activeProfile = profile,
                defaultRoute = defRoute,
                defaultProviderName = defRoute?.providerId?.let { providersById[it]?.provider?.name }.orEmpty(),
                utilityRoute = utilRoute,
                utilityProviderName = utilRoute?.providerId?.let { providersById[it]?.provider?.name }.orEmpty(),
                circuitStates = circuits,
                hasOpenCircuit = openCount > 0,
                openCircuitCount = openCount,
                overrides = overrides
            )
        }
    }

    suspend fun rankCandidates(request: RoutingRequest): List<RouteCandidate> {
        val profile = getRoutingProfile()
        val providers = providerRepository.observeProviders().first()
        val defaultRoute = getCurrentDefaultRoute()
        val utilityRoute = getCurrentUtilityRoute()

        val taskOverride = request.taskId?.let { decodeRoute(storageDao.getSetting("$KEY_TASK_ROUTE_PREFIX$it")) }
        val projectOverride = request.projectId?.let { decodeRoute(storageDao.getSetting("$KEY_PROJECT_ROUTE_PREFIX$it")) }
        val deptId = request.departmentId ?: request.employee?.departmentId
        val deptOverride = deptId?.let { decodeRoute(storageDao.getSetting("$KEY_DEPT_ROUTE_PREFIX$it")) }
        val empPrimary = request.employee?.let { e ->
            if (!e.providerId.isNullOrBlank() && !e.modelId.isNullOrBlank()) ModelRoute(e.providerId, e.modelId) else null
        }
        val empFallback = request.employee?.let { e ->
            if (!e.fallbackProviderId.isNullOrBlank() && !e.fallbackModelId.isNullOrBlank()) {
                ModelRoute(e.fallbackProviderId, e.fallbackModelId)
            } else null
        }

        val eligibleProviders = providers.filter { details ->
            val p = details.provider
            val hasCredentials = details.hasKey ||
                details.urlStatus == UrlValidationStatus.LOCAL_CLEARTEXT_WARNING ||
                p.type == ProviderType.OPENAI_COMPAT ||
                p.type == ProviderType.LOCAL
            p.enabled && p.type != ProviderType.VIDEO_ENDPOINT && hasCredentials
        }

        val candidates = mutableListOf<RouteCandidate>()
        for (details in eligibleProviders) {
            val prov = details.provider
            val circuitState = circuitBreaker.getState(prov.id)
            if (circuitState.status == CircuitStatus.OPEN) {
                continue
            }

            val load = rateLimiter.getLoadSnapshot(prov.id)
            val isLocal = details.urlStatus == UrlValidationStatus.LOCAL_CLEARTEXT_WARNING
            val credBonus = if (details.hasKey || isLocal) 500.0 else 0.0

            val explicitModelsForProvider = listOfNotNull(
                taskOverride?.takeIf { it.providerId == prov.id }?.modelId,
                projectOverride?.takeIf { it.providerId == prov.id }?.modelId,
                deptOverride?.takeIf { it.providerId == prov.id }?.modelId,
                empPrimary?.takeIf { it.providerId == prov.id }?.modelId,
                empFallback?.takeIf { it.providerId == prov.id }?.modelId,
                defaultRoute?.takeIf { it.providerId == prov.id }?.modelId,
                utilityRoute?.takeIf { it.providerId == prov.id }?.modelId
            ).distinct()

            val cachedEntries = details.models.map {
                Triple(
                    it.entity.modelId,
                    it.capabilities,
                    ModelPricingCatalog.sanitizePricePer1M(it.entity.inputPricePer1M) +
                        ModelPricingCatalog.sanitizePricePer1M(it.entity.outputPricePer1M)
                )
            }
            val cachedIds = cachedEntries.map { it.first }.toSet()
            val missingOverrideEntries = explicitModelsForProvider
                .filter { it !in cachedIds }
                .map { id ->
                    Triple(id, com.example.domain.models.ProviderCapabilities(), 0.0)
                }
            val modelEntries = cachedEntries + missingOverrideEntries

            for ((modelId, caps, priceSum) in modelEntries) {
                val route = ModelRoute(prov.id, modelId)
                var score = 100.0 + credBonus
                val reasons = mutableListOf<String>()

                when {
                    taskOverride == route -> {
                        score += 10_000.0
                        reasons += "Task override"
                    }
                    projectOverride == route -> {
                        score += 8_000.0
                        reasons += "Project override"
                    }
                    empPrimary == route -> {
                        score += 6_000.0
                        reasons += "Specialist primary"
                    }
                    deptOverride == route -> {
                        score += 4_000.0
                        reasons += "Department override"
                    }
                    request.preferUtility && utilityRoute == route -> {
                        score += 3_500.0
                        reasons += "Utility model"
                    }
                    defaultRoute == route -> {
                        score += 2_500.0
                        reasons += "Company default"
                    }
                    empFallback == route -> {
                        score += 1_500.0
                        reasons += "Specialist fallback"
                    }
                }

                // Capability matching
                if (request.requireTools) {
                    if (caps.toolCalling) score += 120.0 else score -= 80.0
                }
                if (request.requireVision) {
                    if (caps.vision) score += 200.0 else score -= 350.0
                }
                if (request.requireJson && caps.jsonMode) {
                    score += 40.0
                }
                if (request.estimatedTokens > 0 && caps.contextWindow < request.estimatedTokens) {
                    score -= 400.0
                }

                // Profile scoring
                when (profile) {
                    RoutingProfile.BALANCED -> {
                        if (caps.streaming) score += 20.0
                        score += (caps.contextWindow / 64_000.0).coerceAtMost(25.0)
                        score -= (priceSum * 1.5).coerceAtMost(40.0)
                    }
                    RoutingProfile.QUALITY_FIRST -> {
                        if (caps.toolCalling) score += 90.0
                        score += (caps.contextWindow / 16_000.0).coerceAtMost(120.0)
                    }
                    RoutingProfile.COST_SAVER -> {
                        if (isLocal || priceSum == 0.0) score += 260.0
                        score -= (priceSum * 18.0).coerceAtMost(240.0)
                    }
                    RoutingProfile.SPEED_LOCAL -> {
                        if (isLocal) score += 280.0
                        if (caps.streaming) score += 60.0
                    }
                }

                // Rate-limit headroom & half-open caution
                val inFlightRatio = load.activeInFlight.toDouble() / load.maxConcurrent.coerceAtLeast(1)
                score -= inFlightRatio * 60.0
                score -= (load.recentRateLimitHits * 75.0).coerceAtMost(300.0)
                if (circuitState.status == CircuitStatus.HALF_OPEN) {
                    score -= 150.0
                    reasons += "Half-open probe"
                }

                // Phase 5 optional continuous learning score bias
                val bonus = learnedBonusLookup?.invoke(request, route) ?: 0.0
                if (bonus != 0.0) {
                    score += bonus
                    reasons += if (bonus > 0) "Learned +${bonus.toInt()}" else "Learned ${bonus.toInt()}"
                }

                if (reasons.isEmpty()) reasons += profile.labelEn
                candidates.add(
                    RouteCandidate(
                        route = route,
                        providerName = prov.name,
                        score = score,
                        reason = reasons.joinToString(" • "),
                        capabilities = caps,
                        isLocal = isLocal,
                        effectivePricePer1M = priceSum
                    )
                )
            }
        }

        // Also ensure explicit overrides/defaults aren't dropped if provider has empty model cache and no other hit
        return candidates
            .distinctBy { it.route }
            .sortedByDescending { it.score }
    }

    suspend fun resolveRoutes(request: RoutingRequest): ResolvedEmployeeRoutes {
        val ranked = rankCandidates(request)
        val orderedRoutes = ranked.map { it.route }
        val temperature = request.employee?.temperature ?: 0.4
        val reason = if (orderedRoutes.isNotEmpty()) {
            val top = ranked.first()
            "${top.providerName}/${top.route.modelId} (${top.reason})"
        } else {
            val openCircuits = circuitBreaker.observeStates().first()
                .values.filter { it.status == CircuitStatus.OPEN }
            if (openCircuits.isNotEmpty()) {
                val summary = openCircuits.joinToString(", ") {
                    val sec = (circuitBreaker.remainingCooldownMs(it.providerId) / 1000L).coerceAtLeast(1L)
                    "${it.providerId} OPEN (${sec}s cooldown)"
                }
                "All healthy provider circuits are unavailable: $summary"
            } else {
                "No enabled LLM provider/model configured"
            }
        }
        return ResolvedEmployeeRoutes(
            primary = orderedRoutes.getOrNull(0),
            fallback = orderedRoutes.getOrNull(1),
            temperature = temperature,
            candidates = orderedRoutes,
            routeReason = reason
        )
    }

    private suspend fun getCurrentDefaultRoute(): ModelRoute? {
        val sel = providerRepository.observeDefaultModel().first()
        return if (!sel.providerId.isNullOrBlank() && !sel.modelId.isNullOrBlank()) {
            ModelRoute(sel.providerId, sel.modelId)
        } else null
    }

    private suspend fun getCurrentUtilityRoute(): ModelRoute? {
        val sel = providerRepository.observeUtilityModel().first()
        return if (!sel.providerId.isNullOrBlank() && !sel.modelId.isNullOrBlank()) {
            ModelRoute(sel.providerId, sel.modelId)
        } else null
    }

    private suspend fun logAudit(action: String, detail: String) {
        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = action,
                detail = detail,
                createdAt = System.currentTimeMillis()
            )
        )
    }
}
