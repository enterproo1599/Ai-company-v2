package com.example.domain.engine

import com.example.data.hermes.HermesClient
import com.example.data.hermes.HermesEventMapper
import com.example.data.hermes.HermesServerRegistry
import com.example.data.room.AppDatabase
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.emitAll

/**
 * Unified execution engine contract (Phase F2) implemented identically by
 * [NativeEngine] (wrapping [AgentRuntime]) and [HermesEngine] (remote/Termux Hermes API server).
 */
interface AgentEngine {
    val engineId: String
    fun run(spec: RunSpec): Flow<AgentEvent>
    suspend fun stop(runId: String)
}

class NativeEngine(
    private val runtime: AgentRuntime,
    private val steeringController: RunSteeringController? = null
) : AgentEngine {
    override val engineId: String = "NATIVE"

    override fun run(spec: RunSpec): Flow<AgentEvent> = runtime.run(spec)

    override suspend fun stop(runId: String) {
        steeringController?.requestStop(runId)
    }
}

/**
 * Selects between [NativeEngine] and [HermesEngine] per [RunSpec.engineOverride] or [EmployeeEntity.engine],
 * falling back cleanly to Native if requested and no Hermes server is reachable/configured.
 */
class EngineCoordinator(
    private val nativeEngine: NativeEngine,
    private val serverRegistry: HermesServerRegistry,
    private val database: AppDatabase,
    private val operationRecorder: OperationEventRecorder? = null,
    private val traceRecorder: TraceRecorder? = null,
    private val clientOverride: HermesClient? = null
) {
    suspend fun resolveEngine(spec: RunSpec, fallbackToNativeIfMissing: Boolean = false): Result<AgentEngine> {
        val requested = (spec.engineOverride ?: spec.employee.engine).uppercase()
        if (requested != "HERMES") return Result.success(nativeEngine)

        if (clientOverride != null) {
            return Result.success(
                HermesEngine(
                    client = clientOverride,
                    mapper = HermesEventMapper(database, operationRecorder, traceRecorder),
                    profile = spec.employee.engineRef
                )
            )
        }
        val targetServerId = spec.hermesServerId ?: spec.employee.engineRef?.substringBefore(':')
        val server = if (!targetServerId.isNullOrBlank()) {
            serverRegistry.getServer(targetServerId) ?: serverRegistry.getFirstEnabledServer()
        } else {
            serverRegistry.getFirstEnabledServer()
        }
        if (server == null) {
            return if (fallbackToNativeIfMissing) {
                Result.success(nativeEngine)
            } else {
                Result.failure(
                    IllegalStateException(
                        "No enabled Hermes server configured. Add a Hermes server in Runtime -> Hermes servers or switch engine to NATIVE."
                    )
                )
            }
        }
        val profile = spec.employee.engineRef?.substringAfter(':', "")?.takeIf { it.isNotBlank() }
        return Result.success(
            HermesEngine(
                client = serverRegistry.clientFor(server),
                mapper = HermesEventMapper(database, operationRecorder, traceRecorder),
                profile = profile
            )
        )
    }

    fun run(spec: RunSpec, fallbackToNativeIfMissing: Boolean = false): Flow<AgentEvent> = flow {
        val resolved = resolveEngine(spec, fallbackToNativeIfMissing)
        resolved.fold(
            onSuccess = { engine -> emitAll(engine.run(spec)) },
            onFailure = { err -> emit(AgentEvent.Failed(spec.runId, err.message ?: "Engine resolution failed")) }
        )
    }
}
