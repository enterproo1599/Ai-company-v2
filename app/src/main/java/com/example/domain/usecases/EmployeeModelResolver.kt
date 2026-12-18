package com.example.domain.usecases

import com.example.data.room.dao.OrganizationDao
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.EmployeeModelConfig
import com.example.domain.models.ModelRoute
import com.example.domain.models.ProviderType
import com.example.domain.models.ResolvedEmployeeRoutes
import com.example.domain.models.RoutingRequest
import com.example.domain.repository.ModelSelection
import com.example.domain.repository.ProviderRepository
import kotlinx.coroutines.flow.first

/**
 * Resolves an employee's effective primary, fallback, and ordered failover [ModelRoute] list.
 * Delegates to [ProviderRouter] when available so circuit breakers, routing profiles,
 * rate-limit headroom, and Dept/Project/Task overrides govern every call automatically.
 */
class EmployeeModelResolver(
    private val organizationDao: OrganizationDao,
    private val providerRepository: ProviderRepository,
    private val providerRouter: ProviderRouter? = null
) {
    fun resolve(
        employee: EmployeeEntity?,
        defaultModel: ModelSelection,
        enabledLlmProviderIds: Set<String>? = null
    ): ResolvedEmployeeRoutes {
        val temperature = employee?.temperature ?: 0.4

        val empPrimary = toValidRoute(employee?.providerId, employee?.modelId, enabledLlmProviderIds)
        val companyDefault = toValidRoute(defaultModel.providerId, defaultModel.modelId, enabledLlmProviderIds)
        val effectivePrimary = empPrimary ?: companyDefault

        val empFallback = toValidRoute(
            employee?.fallbackProviderId,
            employee?.fallbackModelId,
            enabledLlmProviderIds
        )
        val effectiveFallback = when {
            empFallback != null && empFallback != effectivePrimary -> empFallback
            empPrimary != null && companyDefault != null && companyDefault != empPrimary -> companyDefault
            else -> null
        }

        return ResolvedEmployeeRoutes(
            primary = effectivePrimary,
            fallback = effectiveFallback,
            temperature = temperature,
            candidates = listOfNotNull(effectivePrimary, effectiveFallback).distinct()
        )
    }

    suspend fun resolveForEmployee(employeeId: String): ResolvedEmployeeRoutes =
        resolveForContext(employeeId = employeeId)

    suspend fun resolveForContext(
        employeeId: String,
        projectId: String? = null,
        taskId: String? = null,
        departmentId: String? = null,
        preferUtility: Boolean = false,
        requireTools: Boolean = false,
        requireVision: Boolean = false,
        requireJson: Boolean = false,
        estimatedTokens: Int = 0
    ): ResolvedEmployeeRoutes {
        val employee = organizationDao.getEmployee(employeeId)
        val router = providerRouter
        if (router != null) {
            return router.resolveRoutes(
                RoutingRequest(
                    employee = employee,
                    departmentId = departmentId ?: employee?.departmentId,
                    projectId = projectId,
                    taskId = taskId,
                    preferUtility = preferUtility,
                    requireTools = requireTools,
                    requireVision = requireVision,
                    requireJson = requireJson,
                    estimatedTokens = estimatedTokens
                )
            )
        }
        val defaultModel = providerRepository.observeDefaultModel().first()
        val enabledIds = providerRepository.observeProviders().first()
            .filter { it.provider.enabled && it.provider.type != ProviderType.VIDEO_ENDPOINT }
            .map { it.provider.id }
            .toSet()
        return resolve(employee, defaultModel, enabledIds)
    }

    suspend fun updateEmployeeModelConfig(employeeId: String, config: EmployeeModelConfig) {
        organizationDao.updateEmployeeModelConfig(
            employeeId = employeeId,
            providerId = config.providerId?.takeIf { it.isNotBlank() },
            modelId = config.modelId?.takeIf { it.isNotBlank() },
            fallbackProviderId = config.fallbackProviderId?.takeIf { it.isNotBlank() },
            fallbackModelId = config.fallbackModelId?.takeIf { it.isNotBlank() },
            temperature = config.temperature.coerceIn(0.0, 2.0)
        )
    }

    private fun toValidRoute(
        providerId: String?,
        modelId: String?,
        enabledProviderIds: Set<String>?
    ): ModelRoute? {
        val p = providerId?.trim().orEmpty()
        val m = modelId?.trim().orEmpty()
        if (p.isEmpty() || m.isEmpty()) return null
        if (enabledProviderIds != null && p !in enabledProviderIds) return null
        return ModelRoute(providerId = p, modelId = m)
    }
}
