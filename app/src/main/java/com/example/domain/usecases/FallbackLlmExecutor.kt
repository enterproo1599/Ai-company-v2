package com.example.domain.usecases

import com.example.data.providers.LlmErrorClass
import com.example.data.providers.LlmErrorClassifier
import com.example.data.providers.ProviderCircuitBreaker
import com.example.data.providers.ProviderRateLimiter
import com.example.domain.models.CircuitStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.ModelRoute
import com.example.domain.models.ResolvedEmployeeRoutes
import com.example.domain.models.StreamEvent
import com.example.domain.repository.ProviderRepository
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

/**
 * Executes an LLM turn across ordered [ResolvedEmployeeRoutes] candidates:
 * - Respects [ProviderCircuitBreaker] states before dispatching
 * - Classifies errors via [LlmErrorClassifier] (401/403 Auth, 402 Quota, 429 RateLimit with Retry-After,
 *   5xx/Network Transient, ToolUnsupported, ContextLengthExceeded, ContentRefusal)
 * - Performs in-provider multi-key rotation before opening circuits or failing over across providers
 * - Automatically fails over to subsequent healthy routes whenever an earlier route fails before emitting output
 * - Records key rotations, circuit openings, and failovers into the routing audit log
 */
class FallbackLlmExecutor(
    private val providerRepository: ProviderRepository,
    private val circuitBreaker: ProviderCircuitBreaker? = null,
    private val rateLimiter: ProviderRateLimiter? = null
) {
    companion object {
        private const val MAX_KEY_ROTATIONS_PER_ROUTE = 3
    }

    fun execute(
        routes: ResolvedEmployeeRoutes,
        requestFactory: (ModelRoute) -> LlmRequest,
        onRouteActivated: (route: ModelRoute, usedFallback: Boolean) -> Unit = { _, _ -> },
        onFallbackTriggered: (failedRoute: ModelRoute, fallbackRoute: ModelRoute, reason: String) -> Unit = { _, _, _ -> }
    ): Flow<StreamEvent> = flow {
        val candidateList = routes.candidates.ifEmpty {
            listOfNotNull(routes.primary, routes.fallback).distinct()
        }

        if (candidateList.isEmpty()) {
            val msg = routes.routeReason.ifBlank {
                "No enabled provider and model configured for this employee or company default"
            }
            emit(StreamEvent.Error(msg, errorClass = LlmErrorClass.UNKNOWN))
            return@flow
        }

        val attemptable = candidateList.filter { route ->
            circuitBreaker?.canAttempt(route.providerId) ?: true
        }
        if (attemptable.isEmpty()) {
            val openSummary = candidateList.distinctBy { it.providerId }.joinToString(", ") { route ->
                val sec = ((circuitBreaker?.remainingCooldownMs(route.providerId) ?: 0L) / 1000L).coerceAtLeast(1L)
                "${route.providerId} (cooldown ${sec}s)"
            }
            emit(
                StreamEvent.Error(
                    message = "All candidate provider circuits are OPEN: $openSummary",
                    errorClass = LlmErrorClass.TRANSIENT
                )
            )
            return@flow
        }

        var lastFailedRoute: ModelRoute? = null
        var lastError: StreamEvent.Error? = null

        for (index in attemptable.indices) {
            val route = attemptable[index]
            val usedFallback = index > 0 || (routes.primary != null && route != routes.primary)
            if (index > 0 && lastFailedRoute != null) {
                val reason = lastError?.message ?: "Previous route failed"
                onFallbackTriggered(lastFailedRoute, route, reason)
                providerRepository.recordRoutingAudit(
                    action = "ROUTE_FAILOVER",
                    detail = "${lastFailedRoute.providerId}:${lastFailedRoute.modelId} -> ${route.providerId}:${route.modelId} ($reason)"
                )
            }

            var keyRotationAttempts = 0
            var routeSucceeded = false
            var emittedOutputOnRoute = false
            var terminalRouteError: StreamEvent.Error? = null

            while (keyRotationAttempts <= MAX_KEY_ROTATIONS_PER_ROUTE) {
                val adapter = providerRepository.getProviderAdapter(route.providerId, route.modelId)
                if (adapter == null) {
                    val reason = "Adapter unavailable for ${route.providerId}"
                    circuitBreaker?.recordFailure(route.providerId, null, reason)
                    terminalRouteError = StreamEvent.Error(reason, errorClass = LlmErrorClass.UNKNOWN)
                    break
                }

                onRouteActivated(route, usedFallback)

                var emittedOutputThisAttempt = false
                var attemptError: StreamEvent.Error? = null
                val pendingTrailingEvents = mutableListOf<StreamEvent>()

                adapter.chat(requestFactory(route)).collect { event ->
                    when (event) {
                        is StreamEvent.TextDelta -> {
                            emittedOutputThisAttempt = true
                            emittedOutputOnRoute = true
                            emit(event)
                        }
                        is StreamEvent.ToolCall -> {
                            emittedOutputThisAttempt = true
                            emittedOutputOnRoute = true
                            emit(event)
                        }
                        is StreamEvent.Error -> {
                            val classified = LlmErrorClassifier.classify(
                                statusCode = event.code,
                                message = event.message,
                                retryAfterMs = event.retryAfterMs
                            )
                            val enriched = event.copy(
                                errorClass = event.errorClass ?: classified.errorClass,
                                retryable = event.retryable || classified.retryable
                            )
                            attemptError = enriched
                            if (classified.errorClass == LlmErrorClass.RATE_LIMIT) {
                                rateLimiter?.recordRateLimitHit(route.providerId)
                            }
                        }
                        is StreamEvent.Usage,
                        is StreamEvent.Done -> {
                            if (attemptError == null) {
                                pendingTrailingEvents.add(event)
                            }
                        }
                    }
                }

                val err = attemptError
                if (err == null) {
                    pendingTrailingEvents.forEach { emit(it) }
                    circuitBreaker?.recordSuccess(route.providerId)
                    routeSucceeded = true
                    break
                }

                val errClass = err.errorClass ?: LlmErrorClassifier.classify(err.code, err.message, err.retryAfterMs).errorClass
                val canRotateSameProvider = !emittedOutputThisAttempt &&
                    (errClass == LlmErrorClass.AUTH ||
                        errClass == LlmErrorClass.QUOTA_EXHAUSTED ||
                        errClass == LlmErrorClass.RATE_LIMIT) &&
                    keyRotationAttempts < MAX_KEY_ROTATIONS_PER_ROUTE &&
                    providerRepository.reportProviderKeyFailure(route.providerId, errClass, err.retryAfterMs)

                if (canRotateSameProvider) {
                    keyRotationAttempts++
                    continue
                }

                // Exhausted keys on this provider (or non-key error)
                val prevStatus = circuitBreaker?.getState(route.providerId)?.status
                circuitBreaker?.recordFailure(route.providerId, err.code, err.message)
                val nextState = circuitBreaker?.getState(route.providerId)
                if (prevStatus != CircuitStatus.OPEN && nextState?.status == CircuitStatus.OPEN) {
                    providerRepository.recordRoutingAudit(
                        action = "CIRCUIT_OPENED",
                        detail = "${route.providerId} circuit OPEN (${errClass.name}): ${err.message.take(140)}"
                    )
                }
                terminalRouteError = err
                break
            }

            if (routeSucceeded) {
                return@flow
            }

            lastFailedRoute = route
            lastError = terminalRouteError
            if (emittedOutputOnRoute || index == attemptable.lastIndex) {
                if (terminalRouteError != null) {
                    emit(terminalRouteError)
                }
                return@flow
            }
        }

        if (lastError != null) {
            emit(lastError!!)
        }
    }
}
