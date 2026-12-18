package com.example.data.providers

import com.example.domain.models.ProviderLoadSnapshot
import com.example.domain.models.ProviderRateLimitSettings
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * Coordinates global concurrency, per-provider concurrency semaphores,
 * minimum inter-request spacing per provider, and live headroom telemetry.
 */
class ProviderRateLimiter(
    globalMaxConcurrent: Int = 6,
    private val defaultProviderMaxConcurrent: Int = 3,
    private val defaultMinIntervalMs: Long = 120L,
    private val timeProvider: () -> Long = { System.currentTimeMillis() }
) {
    private val globalSemaphore = Semaphore(globalMaxConcurrent)
    private val providerSemaphores = ConcurrentHashMap<String, Semaphore>()
    private val providerMutexes = ConcurrentHashMap<String, Mutex>()
    private val lastRequestTimestamps = ConcurrentHashMap<String, Long>()
    private val providerLimits = ConcurrentHashMap<String, ProviderRateLimitSettings>()
    private val inFlightCounters = ConcurrentHashMap<String, AtomicInteger>()
    private val rateLimitHitsWindow = ConcurrentHashMap<String, MutableList<Long>>()
    private val _loadSnapshots = MutableStateFlow<Map<String, ProviderLoadSnapshot>>(emptyMap())

    fun observeLoadSnapshots(): Flow<Map<String, ProviderLoadSnapshot>> = _loadSnapshots.asStateFlow()

    fun getLimitSettings(providerId: String): ProviderRateLimitSettings =
        providerLimits[providerId] ?: ProviderRateLimitSettings(
            maxConcurrent = defaultProviderMaxConcurrent,
            minIntervalMs = defaultMinIntervalMs
        )

    fun configureProvider(providerId: String, maxConcurrent: Int, minIntervalMs: Long) {
        val safeConcurrent = maxConcurrent.coerceIn(1, 16)
        val safeInterval = minIntervalMs.coerceIn(0L, 10_000L)
        providerLimits[providerId] = ProviderRateLimitSettings(safeConcurrent, safeInterval)
        providerSemaphores[providerId] = Semaphore(safeConcurrent)
        publishLoad(providerId)
    }

    fun recordRateLimitHit(providerId: String) {
        val now = timeProvider()
        val list = rateLimitHitsWindow.getOrPut(providerId) { mutableListOf() }
        synchronized(list) {
            list.removeAll { now - it > 60_000L }
            list.add(now)
        }
        publishLoad(providerId)
    }

    fun getLoadSnapshot(providerId: String): ProviderLoadSnapshot {
        val limits = getLimitSettings(providerId)
        val inFlight = inFlightCounters[providerId]?.get() ?: 0
        val now = timeProvider()
        val hits = rateLimitHitsWindow[providerId]?.let { list ->
            synchronized(list) {
                list.removeAll { now - it > 60_000L }
                list.size
            }
        } ?: 0
        return ProviderLoadSnapshot(
            providerId = providerId,
            activeInFlight = inFlight,
            maxConcurrent = limits.maxConcurrent,
            minIntervalMs = limits.minIntervalMs,
            recentRateLimitHits = hits
        )
    }

    suspend fun <T> withPermit(providerId: String, block: suspend () -> T): T {
        val limits = getLimitSettings(providerId)
        val providerSem = providerSemaphores.getOrPut(providerId) { Semaphore(limits.maxConcurrent) }
        val mutex = providerMutexes.getOrPut(providerId) { Mutex() }
        val inFlight = inFlightCounters.getOrPut(providerId) { AtomicInteger(0) }

        globalSemaphore.acquire()
        try {
            providerSem.acquire()
            inFlight.incrementAndGet()
            publishLoad(providerId)
            try {
                mutex.withLock {
                    val now = timeProvider()
                    val last = lastRequestTimestamps[providerId] ?: 0L
                    val waitMs = (last + limits.minIntervalMs) - now
                    if (waitMs > 0L) {
                        delay(waitMs)
                    }
                    lastRequestTimestamps[providerId] = timeProvider()
                }
                return block()
            } finally {
                inFlight.decrementAndGet().coerceAtLeast(0)
                providerSem.release()
                publishLoad(providerId)
            }
        } finally {
            globalSemaphore.release()
        }
    }

    private fun publishLoad(providerId: String) {
        val snapshot = getLoadSnapshot(providerId)
        _loadSnapshots.update { current -> current + (providerId to snapshot) }
    }
}
