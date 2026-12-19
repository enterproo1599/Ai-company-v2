package com.example.data.hermes

import com.example.domain.models.ChatMessage
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.Serializable

@Serializable
data class HermesCapabilities(
    val version: String = "unknown",
    val apiVersion: String = "v1",
    val defaultModel: String = "hermes-agent",
    val models: List<String> = listOf("hermes-agent"),
    val supportsRuns: Boolean = false,
    val supportsChatCompletions: Boolean = true,
    val supportsResponses: Boolean = false,
    val supportsSse: Boolean = true,
    val supportsToolProgress: Boolean = false,
    val supportsApprovals: Boolean = false,
    val supportsJobs: Boolean = false,
    val supportsSessions: Boolean = false,
    val supportsProfiles: Boolean = false,
    val rawFeaturesJson: String = "{}"
)

@Serializable
data class HermesRunHandle(
    val runId: String,
    val status: String = "queued",
    val sessionId: String? = null
)

@Serializable
data class HermesJob(
    val id: String,
    val name: String,
    val schedule: String = "",
    val enabled: Boolean = true,
    val lastRunAt: String? = null,
    val lastStatus: String? = null
)

sealed interface HermesChunk {
    data class TextDelta(val text: String) : HermesChunk
    data class ToolProgress(
        val callId: String,
        val tool: String,
        val status: String,
        val summary: String = "",
        val argumentsJson: String = "{}",
        val durationMs: Long = 0L,
        val success: Boolean = true
    ) : HermesChunk
    data class Usage(val inTokens: Int, val outTokens: Int, val costUsd: Double = 0.0) : HermesChunk
    data class Done(val finishReason: String = "stop") : HermesChunk
}

sealed interface HermesEvent {
    val eventId: String?

    data class Started(override val eventId: String?, val runId: String, val sessionId: String?, val model: String?) : HermesEvent
    data class Thought(override val eventId: String?, val text: String) : HermesEvent
    data class TextDelta(override val eventId: String?, val text: String) : HermesEvent
    data class ToolProgress(
        override val eventId: String?,
        val callId: String,
        val tool: String,
        val status: String, // "started" | "completed" | "failed"
        val arguments: String = "",
        val output: String = "",
        val durationMs: Long = 0L,
        val success: Boolean = true
    ) : HermesEvent
    data class ApprovalRequested(
        override val eventId: String?,
        val approvalId: String,
        val tool: String,
        val commandPreview: String,
        val reason: String
    ) : HermesEvent
    data class Completed(
        override val eventId: String?,
        val summary: String,
        val inTokens: Int = 0,
        val outTokens: Int = 0,
        val costUsd: Double = 0.0
    ) : HermesEvent
    data class Failed(override val eventId: String?, val reason: String) : HermesEvent
}

enum class HermesErrorKind {
    UNAUTHORIZED,
    FORBIDDEN,
    RATE_LIMITED,
    SERVER_ERROR,
    OFFLINE,
    TLS_BLOCKED,
    UNSUPPORTED_CAPABILITY
}

class HermesApiException(
    val kind: HermesErrorKind,
    val httpCode: Int? = null,
    val messageEn: String,
    val messageAr: String
) : IllegalStateException("$messageEn ($messageAr)")

/**
 * Contract for communicating with an external Hermes Agent HTTP/SSE API server
 * (`NousResearch/hermes-agent`, gateway API server).
 */
interface HermesClient {
    suspend fun capabilities(): Result<HermesCapabilities>
    fun chat(
        messages: List<ChatMessage>,
        sessionId: String?,
        stream: Boolean = true,
        modelOverride: String? = null
    ): Flow<HermesChunk>
    suspend fun startRun(
        prompt: String,
        sessionId: String?,
        instructions: String?,
        profile: String? = null
    ): Result<HermesRunHandle>
    fun runEvents(runId: String, lastEventId: String? = null): Flow<HermesEvent>
    suspend fun stopRun(runId: String): Result<Unit>
    suspend fun resolveApproval(
        runId: String,
        approvalId: String,
        approved: Boolean,
        reason: String? = null
    ): Result<Unit>
    suspend fun listJobs(): Result<List<HermesJob>>
}
