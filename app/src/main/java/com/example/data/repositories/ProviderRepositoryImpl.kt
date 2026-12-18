package com.example.data.repositories

import com.example.data.providers.AnthropicProvider
import com.example.data.providers.AzureOpenAiProvider
import com.example.data.providers.CapabilityProbeService
import com.example.data.providers.GeminiProvider
import com.example.data.providers.LlmProvider
import com.example.data.providers.ModelPricingCatalog
import com.example.data.providers.OpenAiCompatProvider
import com.example.data.providers.OpenAiProvider
import com.example.data.providers.ProviderRateLimiter
import com.example.data.room.dao.ProviderDao
import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.ModelInfoEntity
import com.example.data.room.entity.ProviderEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.room.entity.UsageRecordEntity
import com.example.data.security.KeyPoolManager
import com.example.data.security.KeyVault
import com.example.data.security.ProviderKeyEntry
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderPresets
import com.example.domain.models.ProviderType
import com.example.domain.repository.ModelSelection
import com.example.domain.repository.ModelWithCapabilities
import com.example.domain.repository.ProviderHealthInfo
import com.example.domain.repository.ProviderHealthStatus
import com.example.domain.repository.ProviderRepository
import com.example.domain.repository.ProviderWithDetails
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import java.util.UUID

class ProviderRepositoryImpl(
    private val providerDao: ProviderDao,
    private val storageDao: StorageDao,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient,
    private val rateLimiter: ProviderRateLimiter,
    private val capabilityProbeService: CapabilityProbeService = CapabilityProbeService(),
    private val keyPoolManager: KeyPoolManager = KeyPoolManager(keyVault, storageDao)
) : ProviderRepository {

    private val json = Json { ignoreUnknownKeys = true }
    private val healthStateMap = MutableStateFlow<Map<String, ProviderHealthInfo>>(emptyMap())
    private val vaultRefreshTrigger = MutableStateFlow(0L)

    override fun observeProviders(): Flow<List<ProviderWithDetails>> = combine(
        providerDao.observeProviders(),
        providerDao.observeAllModels(),
        healthStateMap,
        vaultRefreshTrigger,
        storageDao.observeSettingsByPrefix(KeyPoolManager.KEY_POOL_PREFIX)
    ) { providers, models, healthMap, _, _ ->
        val modelsByProvider = models.groupBy { it.providerId }
        providers.map { provider ->
            val pool = keyPoolManager.getPool(provider.id, provider.keyAlias)
            val hasKey = keyPoolManager.hasAnyUsableKey(provider.id, provider.keyAlias) || pool.isNotEmpty()
            val masked = pool.firstOrNull { it.enabled }?.maskedPreview
                ?: keyVault.getMaskedPreview(provider.keyAlias)
            val urlStatus = ProviderUrlValidator.validateBaseUrl(provider.baseUrl)
            val defaultHealth = when {
                !provider.enabled -> ProviderHealthInfo(ProviderHealthStatus.DISABLED)
                else -> ProviderHealthInfo(ProviderHealthStatus.UNTESTED)
            }
            val effectiveHealth = if (!provider.enabled) {
                ProviderHealthInfo(ProviderHealthStatus.DISABLED)
            } else {
                healthMap[provider.id] ?: defaultHealth
            }
            val parsedModels = (modelsByProvider[provider.id] ?: emptyList()).map { entity ->
                ModelWithCapabilities(
                    entity = entity,
                    capabilities = decodeCapabilities(entity.capabilitiesJson)
                )
            }
            ProviderWithDetails(
                provider = provider,
                hasKey = hasKey,
                maskedKey = masked,
                urlStatus = urlStatus,
                health = effectiveHealth,
                models = parsedModels,
                keyPool = pool
            )
        }
    }

    override fun observeDefaultModel(): Flow<ModelSelection> = combine(
        storageDao.observeSetting(KEY_DEFAULT_PROVIDER_ID),
        storageDao.observeSetting(KEY_DEFAULT_MODEL_ID)
    ) { providerId, modelId ->
        ModelSelection(providerId = providerId, modelId = modelId)
    }

    override fun observeUtilityModel(): Flow<ModelSelection> = combine(
        storageDao.observeSetting(KEY_UTILITY_PROVIDER_ID),
        storageDao.observeSetting(KEY_UTILITY_MODEL_ID)
    ) { providerId, modelId ->
        ModelSelection(providerId = providerId, modelId = modelId)
    }

    override fun observeTotalSpendUsd(): Flow<Double> = storageDao.observeTotalSpendUsd()

    override suspend fun saveProvider(
        existingId: String?,
        type: ProviderType,
        name: String,
        baseUrl: String,
        plainApiKey: String?,
        enabled: Boolean,
        initialModelId: String?
    ): Result<String> {
        val cleanName = name.trim()
        val cleanUrl = baseUrl.trim().trimEnd('/')
        if (cleanName.isEmpty()) {
            return Result.failure(IllegalArgumentException("Provider name is required"))
        }
        val urlStatus = ProviderUrlValidator.validateBaseUrl(cleanUrl)
        if (urlStatus == UrlValidationStatus.INVALID_URL || urlStatus == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
            return Result.failure(
                IllegalArgumentException(
                    if (urlStatus == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
                        "Public endpoints must use https:// (cleartext http:// is allowed only for local/LAN hosts)"
                    } else {
                        "Enter a valid http(s):// base URL"
                    }
                )
            )
        }

        val cleanKey = plainApiKey?.trim()?.takeIf { it.isNotEmpty() }
        if (cleanKey != null && ProviderPresets.isNvidiaCloudUrl(cleanUrl) && !cleanKey.startsWith("nvapi-")) {
            return Result.failure(
                IllegalArgumentException("NVIDIA NIM Cloud API keys must start with 'nvapi-'")
            )
        }

        val id = existingId ?: "prov_${UUID.randomUUID().toString().take(8)}"
        val existing = existingId?.let { providerDao.getProvider(it) }
        val keyAlias = existing?.keyAlias ?: "key_$id"
        val createdAt = existing?.createdAt ?: System.currentTimeMillis()

        val entity = ProviderEntity(
            id = id,
            type = type,
            name = cleanName,
            baseUrl = cleanUrl,
            keyAlias = keyAlias,
            enabled = enabled,
            createdAt = createdAt
        )
        providerDao.upsertProvider(entity)

        if (cleanKey != null) {
            keyPoolManager.addKey(
                providerId = id,
                primaryAlias = keyAlias,
                label = "Primary",
                plainKey = cleanKey,
                overwritePrimaryIfSingle = true
            )
            vaultRefreshTrigger.value = System.currentTimeMillis()
        }

        val cleanModel = initialModelId?.trim().orEmpty()
        if (cleanModel.isNotEmpty()) {
            saveModel(
                providerId = id,
                modelId = cleanModel,
                capabilities = defaultCapabilitiesForType(type),
                inputPricePer1M = 0.0,
                outputPricePer1M = 0.0
            )
            // If no default model is configured yet and this is an LLM provider, set it as default.
            val currentDefault = storageDao.getSetting(KEY_DEFAULT_PROVIDER_ID)
            if (currentDefault.isNullOrBlank() && type != ProviderType.VIDEO_ENDPOINT) {
                setDefaultModel(id, cleanModel)
            }
        }

        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = if (existing == null) "PROVIDER_ADDED" else "PROVIDER_UPDATED",
                detail = "${entity.type}: ${entity.name}",
                createdAt = System.currentTimeMillis()
            )
        )
        return Result.success(id)
    }

    override suspend fun deleteProvider(providerId: String) {
        val existing = providerDao.getProvider(providerId) ?: return
        keyPoolManager.deleteAllForProvider(providerId, existing.keyAlias)
        providerDao.deleteProvider(providerId)
        healthStateMap.update { it - providerId }
        vaultRefreshTrigger.value = System.currentTimeMillis()
        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = "PROVIDER_DELETED",
                detail = existing.name,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    override suspend fun toggleProviderEnabled(providerId: String, enabled: Boolean) {
        val existing = providerDao.getProvider(providerId) ?: return
        providerDao.updateProvider(existing.copy(enabled = enabled))
    }

    override suspend fun addProviderKey(
        providerId: String,
        label: String,
        plainApiKey: String
    ): Result<ProviderKeyEntry> = runCatching {
        val provider = providerDao.getProvider(providerId)
            ?: throw IllegalArgumentException("Provider not found")
        val trimmed = plainApiKey.trim()
        require(trimmed.isNotEmpty()) { "API key cannot be blank" }
        if (ProviderPresets.isNvidiaCloudUrl(provider.baseUrl) && !trimmed.startsWith("nvapi-")) {
            throw IllegalArgumentException("NVIDIA NIM Cloud API keys must start with 'nvapi-'")
        }
        val entry = keyPoolManager.addKey(
            providerId = providerId,
            primaryAlias = provider.keyAlias,
            label = label,
            plainKey = trimmed,
            overwritePrimaryIfSingle = false
        )
        vaultRefreshTrigger.value = System.currentTimeMillis()
        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = "PROVIDER_KEY_ADDED",
                detail = "${provider.name}: ${entry.label} (${entry.maskedPreview})",
                createdAt = System.currentTimeMillis()
            )
        )
        entry
    }

    override suspend fun toggleProviderKey(providerId: String, keyId: String, enabled: Boolean) {
        val provider = providerDao.getProvider(providerId) ?: return
        keyPoolManager.toggleKeyEnabled(providerId, provider.keyAlias, keyId, enabled)
        vaultRefreshTrigger.value = System.currentTimeMillis()
    }

    override suspend fun deleteProviderKey(providerId: String, keyId: String) {
        val provider = providerDao.getProvider(providerId) ?: return
        keyPoolManager.deleteKey(providerId, provider.keyAlias, keyId)
        vaultRefreshTrigger.value = System.currentTimeMillis()
    }

    override suspend fun testConnection(providerId: String): Result<String> {
        val provider = providerDao.getProvider(providerId)
            ?: return Result.failure(IllegalArgumentException("Provider not found"))
        if (provider.type == ProviderType.VIDEO_ENDPOINT) {
            healthStateMap.update { it + (providerId to ProviderHealthInfo(ProviderHealthStatus.TESTING)) }
            val probeResult = com.example.data.files.HttpVideoProvider(providerDao, keyVault, httpClient)
                .testEndpoint(provider)
            probeResult.fold(
                onSuccess = { msg ->
                    healthStateMap.update { it + (providerId to ProviderHealthInfo(ProviderHealthStatus.CONNECTED, msg)) }
                },
                onFailure = { ex ->
                    val msg = ex.message ?: "Connection failed"
                    val status = when {
                        msg.contains("401") || msg.contains("403") -> ProviderHealthStatus.AUTH_ERROR
                        msg.contains("429") -> ProviderHealthStatus.RATE_LIMITED
                        else -> ProviderHealthStatus.ERROR
                    }
                    healthStateMap.update { it + (providerId to ProviderHealthInfo(status, msg)) }
                }
            )
            return probeResult
        }

        healthStateMap.update {
            it + (providerId to ProviderHealthInfo(ProviderHealthStatus.TESTING))
        }

        val models = providerDao.observeModelsForProvider(providerId).first()
        val probeModelId = resolveProbeModelId(provider, models)
        val adapter = buildAdapter(
            provider = provider,
            selectedCaps = models.firstOrNull { it.modelId == probeModelId }?.let { decodeCapabilities(it.capabilitiesJson) },
            pricingLookup = buildPricingLookup(models),
            probeFallbackModelId = probeModelId
        ) ?: return Result.failure(IllegalStateException("Adapter unavailable"))

        val result = adapter.testConnection()
        result.fold(
            onSuccess = { msg ->
                healthStateMap.update {
                    it + (providerId to ProviderHealthInfo(ProviderHealthStatus.CONNECTED, msg))
                }
            },
            onFailure = { ex ->
                val msg = ex.message ?: "Connection failed"
                val status = when {
                    msg.contains("401") || msg.contains("403") -> ProviderHealthStatus.AUTH_ERROR
                    msg.contains("429") -> ProviderHealthStatus.RATE_LIMITED
                    else -> ProviderHealthStatus.ERROR
                }
                healthStateMap.update {
                    it + (providerId to ProviderHealthInfo(status, msg))
                }
            }
        )
        return result
    }

    override suspend fun fetchModels(providerId: String): Result<List<ModelWithCapabilities>> {
        val provider = providerDao.getProvider(providerId)
            ?: return Result.failure(IllegalArgumentException("Provider not found"))
        val existingList = providerDao.observeModelsForProvider(providerId).first()
        val probeModelId = resolveProbeModelId(provider, existingList)
        val adapter = buildAdapter(
            provider = provider,
            selectedCaps = null,
            pricingLookup = buildPricingLookup(existingList),
            probeFallbackModelId = probeModelId
        ) ?: return Result.failure(UnsupportedOperationException("Adapter unavailable for ${provider.type}"))

        val existingModels = existingList.associateBy { it.modelId }
        val (fallbackIn, fallbackOut) = readFallbackPrices()
        val result = adapter.listModels()
        return result.map { fetched ->
            val entities = fetched.map { info ->
                val prev = existingModels[info.id]
                val baseCaps = prev?.let { decodeCapabilities(it.capabilitiesJson) } ?: info.capabilities
                val resolvedPricing = ModelPricingCatalog.resolveDefaults(
                    baseUrl = provider.baseUrl,
                    modelId = info.id,
                    requestedInPrice = prev?.inputPricePer1M ?: info.inputPricePer1M,
                    requestedOutPrice = prev?.outputPricePer1M ?: info.outputPricePer1M,
                    requestedCaps = baseCaps,
                    fallbackInPricePer1M = fallbackIn,
                    fallbackOutPricePer1M = fallbackOut
                )
                val finalCaps = baseCaps.copy(pricingVerified = resolvedPricing.pricingVerified)
                ModelInfoEntity(
                    id = prev?.id ?: "${providerId}__${info.id}",
                    providerId = providerId,
                    modelId = info.id,
                    capabilitiesJson = encodeCapabilities(finalCaps),
                    inputPricePer1M = resolvedPricing.inputPricePer1M,
                    outputPricePer1M = resolvedPricing.outputPricePer1M
                )
            }
            if (entities.isNotEmpty()) {
                providerDao.upsertModels(entities)
            }
            entities.map { entity ->
                ModelWithCapabilities(entity, decodeCapabilities(entity.capabilitiesJson))
            }
        }
    }

    override suspend fun saveModel(
        providerId: String,
        modelId: String,
        capabilities: ProviderCapabilities,
        inputPricePer1M: Double,
        outputPricePer1M: Double
    ) {
        val cleanModelId = modelId.trim()
        if (cleanModelId.isEmpty()) return
        val provider = providerDao.getProvider(providerId)
        val existing = providerDao.observeModelsForProvider(providerId).first()
            .firstOrNull { it.modelId == cleanModelId }
        val (fallbackIn, fallbackOut) = readFallbackPrices()
        val resolvedPricing = ModelPricingCatalog.resolveDefaults(
            baseUrl = provider?.baseUrl.orEmpty(),
            modelId = cleanModelId,
            requestedInPrice = inputPricePer1M,
            requestedOutPrice = outputPricePer1M,
            requestedCaps = capabilities,
            fallbackInPricePer1M = fallbackIn,
            fallbackOutPricePer1M = fallbackOut
        )
        val finalCaps = capabilities.copy(pricingVerified = resolvedPricing.pricingVerified)
        val entity = ModelInfoEntity(
            id = existing?.id ?: "${providerId}__$cleanModelId",
            providerId = providerId,
            modelId = cleanModelId,
            capabilitiesJson = encodeCapabilities(finalCaps),
            inputPricePer1M = resolvedPricing.inputPricePer1M,
            outputPricePer1M = resolvedPricing.outputPricePer1M
        )
        providerDao.upsertModels(listOf(entity))
    }

    override suspend fun deleteModel(modelEntityId: String) {
        providerDao.deleteModel(modelEntityId)
    }

    override suspend fun setDefaultModel(providerId: String, modelId: String) {
        storageDao.putSetting(SettingEntity(KEY_DEFAULT_PROVIDER_ID, providerId))
        storageDao.putSetting(SettingEntity(KEY_DEFAULT_MODEL_ID, modelId))
    }

    override suspend fun setUtilityModel(providerId: String, modelId: String) {
        storageDao.putSetting(SettingEntity(KEY_UTILITY_PROVIDER_ID, providerId))
        storageDao.putSetting(SettingEntity(KEY_UTILITY_MODEL_ID, modelId))
    }

    override suspend fun probeModelCapabilities(
        providerId: String,
        modelId: String,
        includeVision: Boolean
    ): Result<ModelWithCapabilities> {
        val provider = providerDao.getProvider(providerId)
            ?: return Result.failure(IllegalArgumentException("Provider not found"))
        if (provider.type == ProviderType.VIDEO_ENDPOINT) {
            return Result.failure(UnsupportedOperationException("Video endpoints are tested via Test Connection"))
        }
        val cleanModelId = modelId.trim()
        if (cleanModelId.isEmpty()) {
            return Result.failure(IllegalArgumentException("Model ID is required for capability probe"))
        }

        val models = providerDao.observeModelsForProvider(providerId).first()
        val existing = models.firstOrNull { it.modelId == cleanModelId }
        val currentCaps = existing?.let { decodeCapabilities(it.capabilitiesJson) }
            ?: defaultCapabilitiesForType(provider.type)
        val pricingLookup = buildPricingLookup(models)

        val probeResult = capabilityProbeService.probeModel(
            adapterFactory = { overrideCaps ->
                buildAdapter(provider, overrideCaps, pricingLookup, cleanModelId)
                    ?: throw IllegalStateException("Unsupported provider type ${provider.type}")
            },
            modelId = cleanModelId,
            currentCaps = currentCaps,
            includeVision = includeVision
        )

        val (fallbackIn, fallbackOut) = readFallbackPrices()
        return probeResult.map { report ->
            val resolvedPricing = ModelPricingCatalog.resolveDefaults(
                baseUrl = provider.baseUrl,
                modelId = cleanModelId,
                requestedInPrice = existing?.inputPricePer1M ?: 0.0,
                requestedOutPrice = existing?.outputPricePer1M ?: 0.0,
                requestedCaps = report.updatedCapabilities,
                fallbackInPricePer1M = fallbackIn,
                fallbackOutPricePer1M = fallbackOut
            )
            val persistedCaps = report.updatedCapabilities.copy(
                pricingVerified = resolvedPricing.pricingVerified
            )
            val entity = ModelInfoEntity(
                id = existing?.id ?: "${providerId}__$cleanModelId",
                providerId = providerId,
                modelId = cleanModelId,
                capabilitiesJson = encodeCapabilities(persistedCaps),
                inputPricePer1M = resolvedPricing.inputPricePer1M,
                outputPricePer1M = resolvedPricing.outputPricePer1M
            )
            providerDao.upsertModels(listOf(entity))
            storageDao.insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = "chairman",
                    action = "CAPABILITY_PROBED",
                    detail = "${provider.name}/$cleanModelId: ${report.summary}",
                    createdAt = System.currentTimeMillis()
                )
            )
            ModelWithCapabilities(entity, persistedCaps)
        }
    }

    override suspend fun getProviderAdapter(providerId: String, modelId: String?): LlmProvider? {
        val provider = providerDao.getProvider(providerId) ?: return null
        if (!provider.enabled) return null
        val models = providerDao.observeModelsForProvider(providerId).first()
        val selectedModel = modelId?.let { id -> models.firstOrNull { it.modelId == id } }
        val selectedCaps = selectedModel?.let { decodeCapabilities(it.capabilitiesJson) }
        val probeModelId = modelId ?: resolveProbeModelId(provider, models)
        return buildAdapter(provider, selectedCaps, buildPricingLookup(models), probeModelId)
    }

    override suspend fun reportProviderKeyFailure(
        providerId: String,
        errorClass: com.example.data.providers.LlmErrorClass,
        retryAfterMs: Long?
    ): Boolean {
        val provider = providerDao.getProvider(providerId) ?: return false
        val targetStatus = when (errorClass) {
            com.example.data.providers.LlmErrorClass.AUTH -> com.example.data.security.ProviderKeyStatus.INVALID
            com.example.data.providers.LlmErrorClass.QUOTA_EXHAUSTED -> com.example.data.security.ProviderKeyStatus.QUOTA_EXHAUSTED
            com.example.data.providers.LlmErrorClass.RATE_LIMIT -> com.example.data.security.ProviderKeyStatus.RATE_LIMITED
            else -> return false
        }
        val untilMs = if (targetStatus == com.example.data.security.ProviderKeyStatus.RATE_LIMITED) {
            System.currentTimeMillis() + (retryAfterMs?.coerceIn(1_000L, 600_000L) ?: 60_000L)
        } else {
            0L
        }
        val report = keyPoolManager.reportLastKeyFailure(
            providerId = providerId,
            primaryAlias = provider.keyAlias,
            status = targetStatus,
            rateLimitedUntilMs = untilMs
        )
        vaultRefreshTrigger.value = System.currentTimeMillis()
        if (report.markedKeyLabel != null) {
            val action = if (report.hasRemainingUsableKeys) "KEY_ROTATED" else "KEY_POOL_EXHAUSTED"
            val detail = "${provider.name}: key '${report.markedKeyLabel}' marked ${targetStatus.name}" +
                if (report.hasRemainingUsableKeys) " — rotated to backup key" else " — no usable keys remaining"
            recordRoutingAudit(action, detail)
        }
        return report.hasRemainingUsableKeys
    }

    override suspend fun recordRoutingAudit(action: String, detail: String) {
        storageDao.insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "router",
                action = action,
                detail = detail,
                createdAt = System.currentTimeMillis()
            )
        )
    }

    private fun buildPricingLookup(models: List<ModelInfoEntity>): (String) -> Pair<Double, Double> = { reqModel ->
        val found = models.firstOrNull { it.modelId == reqModel }
        ModelPricingCatalog.sanitizePricePer1M(found?.inputPricePer1M ?: 0.0) to
            ModelPricingCatalog.sanitizePricePer1M(found?.outputPricePer1M ?: 0.0)
    }

    private suspend fun readFallbackPrices(): Pair<Double, Double> {
        val inPrice = storageDao.getSetting(ModelPricingCatalog.KEY_DEFAULT_FALLBACK_IN_PRICE_1M)
            ?.toDoubleOrNull()?.let { ModelPricingCatalog.sanitizePricePer1M(it) }
            ?.takeIf { it > 0.0 }
            ?: ModelPricingCatalog.DEFAULT_FALLBACK_IN_PRICE_PER_1M
        val outPrice = storageDao.getSetting(ModelPricingCatalog.KEY_DEFAULT_FALLBACK_OUT_PRICE_1M)
            ?.toDoubleOrNull()?.let { ModelPricingCatalog.sanitizePricePer1M(it) }
            ?.takeIf { it > 0.0 }
            ?: ModelPricingCatalog.DEFAULT_FALLBACK_OUT_PRICE_PER_1M
        return inPrice to outPrice
    }

    private fun resolveProbeModelId(provider: ProviderEntity, models: List<ModelInfoEntity>): String? {
        models.firstOrNull()?.modelId?.takeIf { it.isNotBlank() }?.let { return it }
        val cleanBase = provider.baseUrl.trim().trimEnd('/')
        ProviderPresets.all.firstOrNull {
            it.defaultBaseUrl.trimEnd('/') == cleanBase && it.defaultModelId.isNotBlank()
        }?.defaultModelId?.let { return it }
        return when (provider.type) {
            ProviderType.OPENAI, ProviderType.AZURE_OPENAI -> "gpt-4o-mini"
            ProviderType.ANTHROPIC, ProviderType.ANTHROPIC_COMPAT -> "claude-3-5-sonnet-latest"
            ProviderType.GEMINI -> "gemini-2.5-flash"
            ProviderType.OPENAI_COMPAT -> "gpt-4o-mini"
            ProviderType.LOCAL -> "llama3.2"
            ProviderType.VIDEO_ENDPOINT -> null
        }
    }

    private fun defaultCapabilitiesForType(type: ProviderType): ProviderCapabilities = when (type) {
        ProviderType.OPENAI_COMPAT -> ProviderCapabilities(
            streaming = true,
            toolCalling = true,
            jsonMode = false
        )
        ProviderType.LOCAL -> ProviderCapabilities(
            streaming = true,
            toolCalling = true,
            jsonMode = false,
            pricingVerified = true
        )
        ProviderType.OPENAI -> ProviderCapabilities(
            streaming = true,
            toolCalling = true,
            vision = true,
            jsonMode = true,
            contextWindow = 128_000
        )
        ProviderType.AZURE_OPENAI -> ProviderCapabilities(
            streaming = true,
            toolCalling = true,
            vision = true,
            jsonMode = true,
            contextWindow = 128_000
        )
        ProviderType.ANTHROPIC,
        ProviderType.ANTHROPIC_COMPAT -> ProviderCapabilities(
            streaming = true,
            toolCalling = true,
            vision = true,
            jsonMode = false,
            contextWindow = 200_000
        )
        ProviderType.GEMINI -> ProviderCapabilities(
            streaming = true,
            toolCalling = true,
            vision = true,
            nativeWebSearch = true,
            nativeCodeExecution = true,
            jsonMode = true,
            contextWindow = 1_048_576
        )
        ProviderType.VIDEO_ENDPOINT -> ProviderCapabilities(
            streaming = false,
            toolCalling = false,
            jsonMode = false,
            videoGeneration = true
        )
    }

    private fun buildAdapter(
        provider: ProviderEntity,
        selectedCaps: ProviderCapabilities?,
        pricingLookup: (String) -> Pair<Double, Double>,
        probeFallbackModelId: String? = null
    ): LlmProvider? {
        val scopedVault = keyPoolManager.asScopedKeyVault(provider.id, provider.keyAlias)
        val caps = selectedCaps ?: defaultCapabilitiesForType(provider.type)
        return when (provider.type) {
            ProviderType.OPENAI_COMPAT,
            ProviderType.LOCAL -> OpenAiCompatProvider(
                provider = provider,
                keyVault = scopedVault,
                httpClient = httpClient,
                rateLimiter = rateLimiter,
                capabilities = caps,
                modelPricingLookup = pricingLookup,
                probeFallbackModelId = probeFallbackModelId
            )
            ProviderType.OPENAI -> OpenAiProvider(
                provider = provider,
                keyVault = scopedVault,
                httpClient = httpClient,
                rateLimiter = rateLimiter,
                capabilities = caps,
                modelPricingLookup = pricingLookup,
                probeFallbackModelId = probeFallbackModelId
            )
            ProviderType.AZURE_OPENAI -> AzureOpenAiProvider(
                provider = provider,
                keyVault = scopedVault,
                httpClient = httpClient,
                rateLimiter = rateLimiter,
                capabilities = caps,
                modelPricingLookup = pricingLookup,
                probeFallbackModelId = probeFallbackModelId
            )
            ProviderType.ANTHROPIC,
            ProviderType.ANTHROPIC_COMPAT -> AnthropicProvider(
                provider = provider,
                keyVault = scopedVault,
                httpClient = httpClient,
                rateLimiter = rateLimiter,
                capabilities = caps,
                modelPricingLookup = pricingLookup,
                probeFallbackModelId = probeFallbackModelId
            )
            ProviderType.GEMINI -> GeminiProvider(
                provider = provider,
                keyVault = scopedVault,
                httpClient = httpClient,
                rateLimiter = rateLimiter,
                capabilities = caps,
                modelPricingLookup = pricingLookup,
                probeFallbackModelId = probeFallbackModelId
            )
            ProviderType.VIDEO_ENDPOINT -> null
        }
    }

    override suspend fun recordUsage(
        employeeId: String?,
        projectId: String?,
        providerId: String,
        model: String,
        inTokens: Int,
        outTokens: Int,
        costUsd: Double
    ) {
        storageDao.insertUsageRecord(
            UsageRecordEntity(
                id = UUID.randomUUID().toString(),
                employeeId = employeeId,
                projectId = projectId,
                providerId = providerId,
                model = model,
                inTokens = inTokens.coerceAtLeast(0),
                outTokens = outTokens.coerceAtLeast(0),
                costUsd = ModelPricingCatalog.sanitizeCostUsd(costUsd),
                createdAt = System.currentTimeMillis()
            )
        )
    }

    private fun decodeCapabilities(raw: String): ProviderCapabilities =
        runCatching { json.decodeFromString<ProviderCapabilities>(raw) }
            .getOrDefault(ProviderCapabilities())

    private fun encodeCapabilities(cap: ProviderCapabilities): String =
        json.encodeToString(cap)

    companion object {
        const val KEY_DEFAULT_PROVIDER_ID = "default_provider_id"
        const val KEY_DEFAULT_MODEL_ID = "default_model_id"
        const val KEY_UTILITY_PROVIDER_ID = "utility_provider_id"
        const val KEY_UTILITY_MODEL_ID = "utility_model_id"
    }
}
