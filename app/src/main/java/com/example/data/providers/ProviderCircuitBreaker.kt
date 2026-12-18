package com.example.data.providers

import com.example.domain.models.CircuitStatus
import com.example.domain.models.ProviderCircuitState
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import java.util.concurrent.ConcurrentHashMap

/**
 * Per-provider circuit breaker protecting execution waves from cascading failures.
 * CLOSED -> OPEN after [failureThreshold] consecutive errors (or immediately on 401/403 auth errors),
 * transitioning automatically to HALF_OPEN once the cooldown expires.
 */
class ProviderCircuitBreaker(
    private val failureThreshold: Int = 3,
    private val transientCooldownMs: Long = 30_000L,
    private val authCooldownMs: Long = 120_000L,
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val states = ConcurrentHashMap<String, ProviderCircuitState>()
    private val _statesFlow = MutableStateFlow<Map<String, ProviderCircuitState>>(emptyMap())

    fun observeStates(): Flow<Map<String, ProviderCircuitState>> = _statesFlow.asStateFlow()

    fun getState(providerId: String): ProviderCircuitState {
        val current = states[providerId] ?: ProviderCircuitState(providerId = providerId)
        val now = timeProvider()
        if (current.status == CircuitStatus.OPEN && now >= current.cooldownUntilMs) {
            val halfOpen = current.copy(status = CircuitStatus.HALF_OPEN, updatedAt = now)
            states[providerId] = halfOpen
            publishSnapshot()
            return halfOpen
        }
        return current
    }

    fun canAttempt(providerId: String): Boolean {
        val state = getState(providerId)
        return state.status != CircuitStatus.OPEN
    }

    fun remainingCooldownMs(providerId: String): Long {
        val state = getState(providerId)
        if (state.status != CircuitStatus.OPEN) return 0L
        return (state.cooldownUntilMs - timeProvider()).coerceAtLeast(0L)
    }

    fun recordSuccess(providerId: String) {
        val now = timeProvider()
        states[providerId] = ProviderCircuitState(
            providerId = providerId,
            status = CircuitStatus.CLOSED,
            consecutiveFailures = 0,
            cooldownUntilMs = 0L,
            lastError = null,
            lastStatusCode = null,
            updatedAt = now
        )
        publishSnapshot()
    }

    fun recordFailure(providerId: String, statusCode: Int? = null, errorMessage: String? = null) {
        val now = timeProvider()
        val prev = getState(providerId)
        val classified = LlmErrorClassifier.classify(statusCode = statusCode, message = errorMessage)
        if (!classified.shouldTripCircuit) {
            return
        }

        val failures = prev.consecutiveFailures + 1
        val shouldOpen = prev.status == CircuitStatus.HALF_OPEN ||
            classified.shouldOpenCircuitImmediately ||
            failures >= failureThreshold
        val cooldown = if (classified.shouldOpenCircuitImmediately) authCooldownMs else transientCooldownMs

        val next = ProviderCircuitState(
            providerId = providerId,
            status = if (shouldOpen) CircuitStatus.OPEN else CircuitStatus.CLOSED,
            consecutiveFailures = failures,
            cooldownUntilMs = if (shouldOpen) now + cooldown else 0L,
            lastError = errorMessage?.take(220),
            lastStatusCode = statusCode,
            updatedAt = now
        )
        states[providerId] = next
        publishSnapshot()
    }

    fun reset(providerId: String) {
        states.remove(providerId)
        publishSnapshot()
    }

    fun resetAll() {
        states.clear()
        publishSnapshot()
    }

    private fun publishSnapshot() {
        _statesFlow.update { states.toMap() }
    }
}
