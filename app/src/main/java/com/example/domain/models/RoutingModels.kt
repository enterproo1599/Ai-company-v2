package com.example.domain.models

import com.example.data.room.entity.EmployeeEntity
import kotlinx.serialization.Serializable

@Serializable
enum class RoutingProfile(
    val id: String,
    val labelEn: String,
    val labelAr: String,
    val descEn: String,
    val descAr: String
) {
    BALANCED(
        id = "balanced",
        labelEn = "Balanced",
        labelAr = "متوازن",
        descEn = "Balances capability fit, circuit health, rate-limit headroom, and moderate cost.",
        descAr = "يوازن بين ملاءمة القدرات وسلامة الدائرة ومعدل الطلبات والتكلفة."
    ),
    QUALITY_FIRST(
        id = "quality_first",
        labelEn = "Quality First",
        labelAr = "الأعلى جودة",
        descEn = "Prioritizes flagship models, large context windows, and native tool calling.",
        descAr = "يفضل النماذج الرائدة وسعة السياق الكبيرة واستدعاء الأدوات الأصلي."
    ),
    COST_SAVER(
        id = "cost_saver",
        labelEn = "Cost Saver",
        labelAr = "توفير التكلفة",
        descEn = "Prioritizes local/free endpoints and lowest verified per-token rates.",
        descAr = "يفضل المزودات المحلية والمجانية وأقل تكلفة موثقة للرموز."
    ),
    SPEED_LOCAL(
        id = "speed_local",
        labelEn = "Speed / Local",
        labelAr = "سرعة / محلي",
        descEn = "Prefers local LAN endpoints (Ollama/LM Studio/NIM) and low-queue streaming routes.",
        descAr = "يفضل الخوادم المحلية على الشبكة والمسارات السريعة ذات الانتظار الأقل."
    );

    companion object {
        fun fromId(raw: String?): RoutingProfile =
            entries.firstOrNull {
                it.id.equals(raw, ignoreCase = true) || it.name.equals(raw, ignoreCase = true)
            } ?: BALANCED
    }
}

enum class CircuitStatus {
    CLOSED,
    OPEN,
    HALF_OPEN
}

data class ProviderCircuitState(
    val providerId: String,
    val status: CircuitStatus = CircuitStatus.CLOSED,
    val consecutiveFailures: Int = 0,
    val cooldownUntilMs: Long = 0L,
    val lastError: String? = null,
    val lastStatusCode: Int? = null,
    val updatedAt: Long = 0L
)

@Serializable
data class ProviderRateLimitSettings(
    val maxConcurrent: Int = 3,
    val minIntervalMs: Long = 120L
)

data class ProviderLoadSnapshot(
    val providerId: String,
    val activeInFlight: Int = 0,
    val maxConcurrent: Int = 3,
    val minIntervalMs: Long = 120L,
    val recentRateLimitHits: Int = 0
)

enum class RouteScopeKind {
    COMPANY_DEFAULT,
    UTILITY,
    DEPARTMENT,
    EMPLOYEE,
    PROJECT,
    TASK
}

data class ScopeRouteOverride(
    val kind: RouteScopeKind,
    val scopeId: String,
    val label: String,
    val providerId: String,
    val modelId: String
)

data class RoutingRequest(
    val employee: EmployeeEntity? = null,
    val departmentId: String? = null,
    val projectId: String? = null,
    val taskId: String? = null,
    val preferUtility: Boolean = false,
    val requireTools: Boolean = false,
    val requireVision: Boolean = false,
    val requireJson: Boolean = false,
    val estimatedTokens: Int = 0
)

data class RouteCandidate(
    val route: ModelRoute,
    val providerName: String,
    val score: Double,
    val reason: String,
    val capabilities: ProviderCapabilities,
    val isLocal: Boolean,
    val effectivePricePer1M: Double
)

data class LiveRouteSnapshot(
    val activeProfile: RoutingProfile = RoutingProfile.BALANCED,
    val defaultRoute: ModelRoute? = null,
    val defaultProviderName: String = "",
    val utilityRoute: ModelRoute? = null,
    val utilityProviderName: String = "",
    val circuitStates: Map<String, ProviderCircuitState> = emptyMap(),
    val hasOpenCircuit: Boolean = false,
    val openCircuitCount: Int = 0,
    val overrides: List<ScopeRouteOverride> = emptyList()
)

data class UndoRouteAction(
    val description: String,
    val previousDefault: ModelRoute?,
    val previousUtility: ModelRoute?,
    val previousSettingPairs: Map<String, String?> = emptyMap(),
    val previousEmployeeConfigs: Map<String, EmployeeModelConfig> = emptyMap()
)
