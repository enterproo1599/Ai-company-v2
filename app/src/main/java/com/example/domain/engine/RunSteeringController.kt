package com.example.domain.engine

import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentLinkedQueue

/**
 * Thread-safe mid-run steering & safe cancellation coordinator (Phase G6).
 *
 * - [enqueueSteer]: adds a Chairman steer message picked up before the next LLM step in [AgentRuntime].
 * - [requestStop]: marks a run for clean stop and invokes any registered cooperative stop hook.
 */
class RunSteeringController {
    private val steerQueues = ConcurrentHashMap<String, ConcurrentLinkedQueue<String>>()
    private val stopFlags = ConcurrentHashMap<String, Boolean>()
    private val stopCallbacks = ConcurrentHashMap<String, suspend () -> Unit>()

    fun enqueueSteer(runId: String, message: String) {
        val clean = message.trim()
        if (clean.isEmpty()) return
        steerQueues.getOrPut(runId) { ConcurrentLinkedQueue() }.add(clean)
    }

    fun drainSteers(runId: String): List<String> {
        val q = steerQueues[runId] ?: return emptyList()
        val out = mutableListOf<String>()
        while (true) {
            val next = q.poll() ?: break
            out.add(next)
        }
        return out
    }

    fun hasPendingSteers(runId: String): Boolean =
        steerQueues[runId]?.isNotEmpty() == true

    fun registerStopCallback(runId: String, onStop: suspend () -> Unit) {
        stopCallbacks[runId] = onStop
    }

    suspend fun requestStop(runId: String) {
        stopFlags[runId] = true
        val cb = stopCallbacks[runId]
        if (cb != null) {
            runCatching { cb.invoke() }
        }
    }

    fun isStopRequested(runId: String): Boolean = stopFlags[runId] == true

    fun clearRun(runId: String) {
        stopFlags.remove(runId)
        stopCallbacks.remove(runId)
        steerQueues.remove(runId)
    }
}
