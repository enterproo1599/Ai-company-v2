package com.example.domain.models

data class ModelRoute(
    val providerId: String,
    val modelId: String
)

data class EmployeeModelConfig(
    val providerId: String? = null,
    val modelId: String? = null,
    val fallbackProviderId: String? = null,
    val fallbackModelId: String? = null,
    val temperature: Double = 0.4
)

data class ResolvedEmployeeRoutes(
    val primary: ModelRoute? = null,
    val fallback: ModelRoute? = null,
    val temperature: Double = 0.4,
    val candidates: List<ModelRoute> = listOfNotNull(primary, fallback).distinct(),
    val routeReason: String = ""
)
