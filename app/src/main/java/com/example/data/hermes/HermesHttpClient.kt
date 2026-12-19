package com.example.data.hermes

import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.longOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.EOFException
import java.io.IOException
import java.util.concurrent.TimeUnit

/**
 * Real OkHttp + SSE implementation of Hermes Agent API Server (`/v1/capabilities`,
 * `/v1/chat/completions`, `/v1/runs`, `/v1/runs/{id}/events`, `/v1/runs/{id}/stop`,
 * `/v1/runs/{id}/approval`, `/v1/jobs`).
 *
 * Strictly enforces HTTPS on public hosts, never logs credentials, caches server capabilities,
 * reconnects SSE streams with `Last-Event-ID`, and translates HTTP errors into AR/EN typed errors.
 */
class HermesHttpClient(
    baseHttpClient: OkHttpClient,
    private val baseUrlProvider: suspend () -> String,
    private val apiKeyProvider: suspend () -> String? = { null },
    private val sseHeartbeatTimeoutMs: Long = 30_000L,
    private val reconnectBackoffMs: Long = 400L,
    private val maxSseReconnects: Int = 2
) : HermesClient {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mediaJson = "application/json; charset=utf-8".toMediaType()

    private val restClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()

    private val sseClient: OkHttpClient = baseHttpClient.newBuilder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .callTimeout(0, TimeUnit.MILLISECONDS)
        .build()

    @Volatile
    private var cachedCapabilities: HermesCapabilities? = null

    fun currentUrlStatus(rawUrl: String): UrlValidationStatus =
        ProviderUrlValidator.validateBaseUrl(rawUrl)

    private suspend fun validatedBaseUrl(): String {
        val raw = baseUrlProvider().trim().trimEnd('/')
        when (ProviderUrlValidator.validateBaseUrl(raw)) {
            UrlValidationStatus.VALID_HTTPS,
            UrlValidationStatus.LOCAL_CLEARTEXT_WARNING -> return raw
            UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED -> throw HermesApiException(
                kind = HermesErrorKind.TLS_BLOCKED,
                messageEn = "HTTPS is required for public Hermes server URL '$raw'. Use https:// or localhost/LAN.",
                messageAr = "يلزم استخدام HTTPS لعنوان خادم هيرمس العام '$raw'."
            )
            UrlValidationStatus.INVALID_URL -> throw HermesApiException(
                kind = HermesErrorKind.OFFLINE,
                messageEn = "Invalid Hermes server URL '$raw'.",
                messageAr = "عنوان خادم هيرمس غير صالح '$raw'."
            )
        }
    }

    private fun mapHttpFailure(code: Int, bodySnippet: String): HermesApiException {
        val clean = bodySnippet.take(240).ifBlank { "HTTP $code" }
        return when (code) {
            401 -> HermesApiException(
                HermesErrorKind.UNAUTHORIZED, 401,
                "Hermes authentication failed (401): check your API token.",
                "فشل التحقق من مفتاح خادم هيرمس (401): تحقق من الرمز."
            )
            403 -> HermesApiException(
                HermesErrorKind.FORBIDDEN, 403,
                "Hermes access forbidden (403): $clean",
                "الوصول مرفوض من خادم هيرمس (403)."
            )
            429 -> HermesApiException(
                HermesErrorKind.RATE_LIMITED, 429,
                "Hermes server rate-limited requests (429): retry shortly.",
                "تم تجاوز حد الطلبات على خادم هيرمس (429): حاول بعد قليل."
            )
            in 500..599 -> HermesApiException(
                HermesErrorKind.SERVER_ERROR, code,
                "Hermes server error ($code): $clean",
                "خطأ داخلي في خادم هيرمس ($code)."
            )
            else -> HermesApiException(
                HermesErrorKind.SERVER_ERROR, code,
                "Hermes returned HTTP $code: $clean",
                "استجاب خادم هيرمس برمز خطأ HTTP $code."
            )
        }
    }

    private fun mapNetworkFailure(ex: Throwable): HermesApiException {
        if (ex is HermesApiException) return ex
        return HermesApiException(
            HermesErrorKind.OFFLINE,
            null,
            "Hermes server unreachable: ${ex.message ?: ex::class.simpleName}",
            "تعذر الاتصال بخادم هيرمس: ${ex.message ?: "غير متاح"}"
        )
    }

    private suspend fun authorizedBuilder(url: String): Request.Builder {
        val b = Request.Builder().url(url)
        val key = apiKeyProvider()?.trim()
        if (!key.isNullOrEmpty()) {
            b.header("Authorization", "Bearer $key")
        }
        return b
    }

    override suspend fun capabilities(): Result<HermesCapabilities> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validatedBaseUrl()
            val req = authorizedBuilder("$base/v1/capabilities").get().build()
            restClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw mapHttpFailure(resp.code, raw)
                val obj = json.parseToJsonElement(raw).jsonObject
                val featuresObj = (obj["features"] as? JsonObject) ?: obj
                fun feat(vararg keys: String, defaultVal: Boolean = false): Boolean {
                    for (k in keys) {
                        val v = (featuresObj[k] as? JsonPrimitive)?.booleanOrNull
                        if (v != null) return v
                    }
                    return defaultVal
                }
                val modelsList = (obj["models"] as? JsonArray)
                    ?.mapNotNull { (it as? JsonPrimitive)?.content?.trim()?.takeIf(String::isNotEmpty) }
                    ?.takeIf { it.isNotEmpty() }
                    ?: listOf((obj["default_model"] as? JsonPrimitive)?.content ?: "hermes-agent")
                HermesCapabilities(
                    version = (obj["version"] as? JsonPrimitive)?.content ?: "unknown",
                    apiVersion = (obj["api_version"] as? JsonPrimitive)?.content ?: "v1",
                    defaultModel = (obj["default_model"] as? JsonPrimitive)?.content ?: modelsList.first(),
                    models = modelsList,
                    supportsRuns = feat("runs"),
                    supportsChatCompletions = feat("chat_completions", defaultVal = true),
                    supportsResponses = feat("responses"),
                    supportsSse = feat("sse", defaultVal = true),
                    supportsToolProgress = feat("tool_progress"),
                    supportsApprovals = feat("approvals"),
                    supportsJobs = feat("jobs"),
                    supportsSessions = feat("sessions"),
                    supportsProfiles = feat("profiles"),
                    rawFeaturesJson = featuresObj.toString()
                ).also { cachedCapabilities = it }
            }
        }.recoverCatching { ex -> throw mapNetworkFailure(ex) }
    }

    override fun chat(
        messages: List<ChatMessage>,
        sessionId: String?,
        stream: Boolean,
        modelOverride: String?
    ): Flow<HermesChunk> = flow {
        val base = validatedBaseUrl()
        val caps = cachedCapabilities
        val model = modelOverride?.takeIf { it.isNotBlank() } ?: caps?.defaultModel ?: "hermes-agent"
        val msgArray = JsonArray(
            messages.map { m ->
                val text = m.parts.joinToString("\n") { p ->
                    when (p) {
                        is Part.Text -> p.text
                        is Part.File -> "[Attached file: ${p.name}]\n${p.contentOrUri.take(8_000)}"
                        is Part.ToolCall -> "[ToolCall ${p.name}]"
                        is Part.ToolResult -> "[ToolResult ${p.name}] ${p.content.take(1_500)}"
                        is Part.Image -> "[Image]"
                    }
                }
                val roleStr = when (m.role) {
                    MessageRole.SYSTEM -> "system"
                    MessageRole.USER -> "user"
                    MessageRole.ASSISTANT -> "assistant"
                    MessageRole.TOOL -> "tool"
                }
                JsonObject(mapOf("role" to JsonPrimitive(roleStr), "content" to JsonPrimitive(text)))
            }
        )
        val bodyObj = JsonObject(
            buildMap {
                put("model", JsonPrimitive(model))
                put("stream", JsonPrimitive(stream))
                put("messages", msgArray)
                if (!sessionId.isNullOrBlank()) put("session_id", JsonPrimitive(sessionId))
            }
        ).toString()

        val reqBuilder = authorizedBuilder("$base/v1/chat/completions")
            .post(bodyObj.toRequestBody(mediaJson))
            .header("Accept", if (stream) "text/event-stream" else "application/json")
        if (!sessionId.isNullOrBlank()) {
            reqBuilder.header("X-Hermes-Session-Id", sessionId)
        }

        val call = (if (stream) sseClient else restClient).newCall(reqBuilder.build())
        call.execute().use { resp ->
            if (!resp.isSuccessful) {
                throw mapHttpFailure(resp.code, resp.body?.string().orEmpty())
            }
            if (!stream) {
                val raw = resp.body?.string().orEmpty()
                val parsed = runCatching { json.parseToJsonElement(raw).jsonObject }.getOrNull()
                val content = parsed?.get("choices")?.let { it as? JsonArray }?.firstOrNull()
                    ?.let { it as? JsonObject }?.get("message")?.let { it as? JsonObject }
                    ?.get("content")?.let { it as? JsonPrimitive }?.content.orEmpty()
                if (content.isNotEmpty()) emit(HermesChunk.TextDelta(content))
                emit(HermesChunk.Done("stop"))
                return@use
            }
            val source = resp.body?.source() ?: return@use
            var curEvent: String? = null
            val dataLines = mutableListOf<String>()

            suspend fun dispatchChatSseFrame(): Boolean {
                if (dataLines.isEmpty()) {
                    curEvent = null
                    return false
                }
                val payload = dataLines.joinToString("\n").trim()
                val evType = curEvent
                dataLines.clear()
                curEvent = null
                if (payload == "[DONE]") {
                    emit(HermesChunk.Done("stop"))
                    return true
                }
                val obj = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return false
                val objType = (obj["type"] as? JsonPrimitive)?.content
                if (evType == "hermes.tool.progress" || objType == "hermes.tool.progress") {
                    emit(
                        HermesChunk.ToolProgress(
                            callId = (obj["call_id"] as? JsonPrimitive)?.content ?: "hp_${System.nanoTime()}",
                            tool = (obj["tool"] as? JsonPrimitive)?.content ?: "tool",
                            status = (obj["status"] as? JsonPrimitive)?.content ?: "running",
                            summary = (obj["summary"] as? JsonPrimitive)?.content.orEmpty(),
                            argumentsJson = (obj["arguments"] as? JsonPrimitive)?.content ?: "{}",
                            durationMs = (obj["duration_ms"] as? JsonPrimitive)?.longOrNull ?: 0L,
                            success = (obj["success"] as? JsonPrimitive)?.booleanOrNull ?: true
                        )
                    )
                    return false
                }
                val usageObj = obj["usage"] as? JsonObject
                if (usageObj != null) {
                    val inTok = (usageObj["prompt_tokens"] as? JsonPrimitive)?.intOrNull ?: 0
                    val outTok = (usageObj["completion_tokens"] as? JsonPrimitive)?.intOrNull ?: 0
                    val cost = (usageObj["cost_usd"] as? JsonPrimitive)?.doubleOrNull ?: 0.0
                    if (inTok > 0 || outTok > 0 || cost > 0.0) {
                        emit(HermesChunk.Usage(inTok, outTok, cost))
                    }
                }
                val choice0 = (obj["choices"] as? JsonArray)?.firstOrNull() as? JsonObject
                val deltaText = ((choice0?.get("delta") as? JsonObject)?.get("content") as? JsonPrimitive)?.content
                if (!deltaText.isNullOrEmpty()) {
                    emit(HermesChunk.TextDelta(deltaText))
                }
                return false
            }

            while (true) {
                var timedOut = false
                val line = withTimeoutOrNull(sseHeartbeatTimeoutMs) {
                    source.readUtf8Line() ?: "\u0000EOF"
                } ?: run {
                    timedOut = true
                    null
                }
                if (timedOut || line == null) {
                    throw HermesApiException(
                        HermesErrorKind.OFFLINE, null,
                        "Hermes SSE stream heartbeat timed out after ${sseHeartbeatTimeoutMs}ms.",
                        "انتهت مهلة نبض البث من خادم هيرمس."
                    )
                }
                if (line == "\u0000EOF") {
                    if (dataLines.isNotEmpty()) dispatchChatSseFrame()
                    break
                }
                if (line.isEmpty()) {
                    if (dispatchChatSseFrame()) break
                } else if (line.startsWith(":")) {
                    // SSE heartbeat comment
                } else if (line.startsWith("event:")) {
                    curEvent = line.removePrefix("event:").trim()
                } else if (line.startsWith("data:")) {
                    dataLines.add(line.removePrefix("data:").trimStart())
                }
            }
            if (dataLines.isNotEmpty()) dispatchChatSseFrame()
        }
    }.flowOn(Dispatchers.IO)

    override suspend fun startRun(
        prompt: String,
        sessionId: String?,
        instructions: String?,
        profile: String?
    ): Result<HermesRunHandle> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validatedBaseUrl()
            val caps = cachedCapabilities ?: capabilities().getOrNull()
            if (caps != null && !caps.supportsRuns) {
                throw HermesApiException(
                    HermesErrorKind.UNSUPPORTED_CAPABILITY, 404,
                    "Connected Hermes server does not advertise /v1/runs.",
                    "خادم هيرمس المتصل لا يدعم واجهة /v1/runs."
                )
            }
            val payload = JsonObject(
                buildMap {
                    put("prompt", JsonPrimitive(prompt))
                    if (!sessionId.isNullOrBlank()) put("session_id", JsonPrimitive(sessionId))
                    if (!instructions.isNullOrBlank()) put("instructions", JsonPrimitive(instructions))
                    if (!profile.isNullOrBlank() && caps?.supportsProfiles == true) put("profile", JsonPrimitive(profile))
                }
            ).toString()
            val req = authorizedBuilder("$base/v1/runs").post(payload.toRequestBody(mediaJson)).build()
            restClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw mapHttpFailure(resp.code, raw)
                val obj = json.parseToJsonElement(raw).jsonObject
                HermesRunHandle(
                    runId = (obj["run_id"] as? JsonPrimitive)?.content ?: error("Missing run_id in Hermes response"),
                    status = (obj["status"] as? JsonPrimitive)?.content ?: "queued",
                    sessionId = (obj["session_id"] as? JsonPrimitive)?.content ?: sessionId
                )
            }
        }.recoverCatching { ex -> throw mapNetworkFailure(ex) }
    }

    override fun runEvents(runId: String, lastEventId: String?): Flow<HermesEvent> = flow {
        val base = validatedBaseUrl()
        var currentLastId = lastEventId
        var attempt = 0
        var terminalReceived = false

        while (!terminalReceived && attempt <= maxSseReconnects) {
            try {
                val reqBuilder = authorizedBuilder("$base/v1/runs/$runId/events")
                    .header("Accept", "text/event-stream")
                    .get()
                if (!currentLastId.isNullOrBlank()) {
                    reqBuilder.header("Last-Event-ID", currentLastId)
                }
                sseClient.newCall(reqBuilder.build()).execute().use { resp ->
                    if (!resp.isSuccessful) {
                        throw mapHttpFailure(resp.code, resp.body?.string().orEmpty())
                    }
                    val source = resp.body?.source() ?: throw EOFException("Empty SSE body")
                    var evId: String? = null
                    var evType: String? = null
                    val dataLines = mutableListOf<String>()

                    suspend fun flushFrame() {
                        if (dataLines.isEmpty()) {
                            evId = null
                            evType = null
                            return
                        }
                        val payload = dataLines.joinToString("\n").trim()
                        val frameId = evId?.also { currentLastId = it }
                        val frameType = evType
                        dataLines.clear()
                        evId = null
                        evType = null
                        if (payload.isBlank() || payload == "[DONE]") return

                        val parsedEvent = parseRunEvent(frameId, frameType, payload)
                        if (parsedEvent != null) {
                            emit(parsedEvent)
                            if (parsedEvent is HermesEvent.Completed || parsedEvent is HermesEvent.Failed) {
                                terminalReceived = true
                            }
                        }
                    }

                    while (!terminalReceived) {
                        var timedOut = false
                        val line = withTimeoutOrNull(sseHeartbeatTimeoutMs) {
                            source.readUtf8Line() ?: "\u0000EOF"
                        } ?: run {
                            timedOut = true
                            null
                        }
                        if (timedOut || line == null) throw IOException("SSE heartbeat timeout")
                        if (line == "\u0000EOF") break
                        if (line.isEmpty()) {
                            flushFrame()
                        } else if (line.startsWith(":")) {
                            // heartbeat keepalive
                        } else if (line.startsWith("id:")) {
                            evId = line.removePrefix("id:").trim()
                        } else if (line.startsWith("event:")) {
                            evType = line.removePrefix("event:").trim()
                        } else if (line.startsWith("data:")) {
                            dataLines.add(line.removePrefix("data:").trimStart())
                        }
                    }
                    if (dataLines.isNotEmpty() && !terminalReceived) {
                        flushFrame()
                    }
                }
                if (!terminalReceived) {
                    attempt++
                    if (attempt > maxSseReconnects) {
                        throw IOException("Hermes run stream ended cleanly before terminal completion event.")
                    }
                    delay(reconnectBackoffMs * attempt)
                }
            } catch (ex: HermesApiException) {
                throw ex
            } catch (ex: IOException) {
                attempt++
                if (attempt > maxSseReconnects) {
                    throw mapNetworkFailure(ex)
                }
                delay(reconnectBackoffMs * attempt)
            }
        }
    }.flowOn(Dispatchers.IO)

    private fun parseRunEvent(frameId: String?, frameType: String?, payload: String): HermesEvent? {
        val obj = runCatching { json.parseToJsonElement(payload).jsonObject }.getOrNull() ?: return null
        val kind = frameType ?: (obj["type"] as? JsonPrimitive)?.content.orEmpty()
        return when (kind) {
            "hermes.run.started" -> HermesEvent.Started(
                eventId = frameId,
                runId = (obj["run_id"] as? JsonPrimitive)?.content.orEmpty(),
                sessionId = (obj["session_id"] as? JsonPrimitive)?.content,
                model = (obj["model"] as? JsonPrimitive)?.content
            )
            "hermes.thought" -> HermesEvent.Thought(
                eventId = frameId,
                text = (obj["text"] as? JsonPrimitive)?.content ?: (obj["thought"] as? JsonPrimitive)?.content.orEmpty()
            )
            "hermes.message.delta" -> HermesEvent.TextDelta(
                eventId = frameId,
                text = (obj["delta"] as? JsonPrimitive)?.content ?: (obj["text"] as? JsonPrimitive)?.content.orEmpty()
            )
            "hermes.tool.progress" -> HermesEvent.ToolProgress(
                eventId = frameId,
                callId = (obj["call_id"] as? JsonPrimitive)?.content ?: "hp_${System.nanoTime()}",
                tool = (obj["tool"] as? JsonPrimitive)?.content ?: "tool",
                status = (obj["status"] as? JsonPrimitive)?.content ?: "started",
                arguments = (obj["arguments"] as? JsonPrimitive)?.content.orEmpty(),
                output = (obj["output"] as? JsonPrimitive)?.content ?: (obj["summary"] as? JsonPrimitive)?.content.orEmpty(),
                durationMs = (obj["duration_ms"] as? JsonPrimitive)?.longOrNull ?: 0L,
                success = (obj["success"] as? JsonPrimitive)?.booleanOrNull ?: true
            )
            "hermes.approval.requested" -> HermesEvent.ApprovalRequested(
                eventId = frameId,
                approvalId = (obj["approval_id"] as? JsonPrimitive)?.content.orEmpty(),
                tool = (obj["tool"] as? JsonPrimitive)?.content ?: "tool",
                commandPreview = (obj["command"] as? JsonPrimitive)?.content ?: (obj["preview"] as? JsonPrimitive)?.content.orEmpty(),
                reason = (obj["reason"] as? JsonPrimitive)?.content ?: "Hermes requested approval."
            )
            "hermes.run.completed" -> {
                val u = obj["usage"] as? JsonObject
                HermesEvent.Completed(
                    eventId = frameId,
                    summary = (obj["summary"] as? JsonPrimitive)?.content ?: (obj["final_answer"] as? JsonPrimitive)?.content.orEmpty(),
                    inTokens = (u?.get("prompt_tokens") as? JsonPrimitive)?.intOrNull ?: 0,
                    outTokens = (u?.get("completion_tokens") as? JsonPrimitive)?.intOrNull ?: 0,
                    costUsd = (u?.get("cost_usd") as? JsonPrimitive)?.doubleOrNull ?: 0.0
                )
            }
            "hermes.run.failed" -> HermesEvent.Failed(
                eventId = frameId,
                reason = (obj["error"] as? JsonPrimitive)?.content ?: (obj["reason"] as? JsonPrimitive)?.content ?: "Hermes run failed."
            )
            else -> null
        }
    }

    override suspend fun stopRun(runId: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val base = validatedBaseUrl()
            val req = authorizedBuilder("$base/v1/runs/$runId/stop")
                .post("{}".toRequestBody(mediaJson))
                .build()
            restClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw mapHttpFailure(resp.code, resp.body?.string().orEmpty())
            }
        }.recoverCatching { ex -> throw mapNetworkFailure(ex) }
    }

    override suspend fun resolveApproval(
        runId: String,
        approvalId: String,
        approved: Boolean,
        reason: String?
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val caps = cachedCapabilities
            if (caps != null && !caps.supportsApprovals) {
                throw HermesApiException(
                    HermesErrorKind.UNSUPPORTED_CAPABILITY, 404,
                    "Connected Hermes server does not advertise remote approvals.",
                    "خادم هيرمس المتصل لا يدعم الموافقات عن بُعد."
                )
            }
            val base = validatedBaseUrl()
            val body = JsonObject(
                buildMap {
                    put("approval_id", JsonPrimitive(approvalId))
                    put("approved", JsonPrimitive(approved))
                    if (!reason.isNullOrBlank()) put("reason", JsonPrimitive(reason))
                }
            ).toString()
            val req = authorizedBuilder("$base/v1/runs/$runId/approval")
                .post(body.toRequestBody(mediaJson))
                .build()
            restClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) throw mapHttpFailure(resp.code, resp.body?.string().orEmpty())
            }
        }.recoverCatching { ex -> throw mapNetworkFailure(ex) }
    }

    override suspend fun listJobs(): Result<List<HermesJob>> = withContext(Dispatchers.IO) {
        runCatching {
            val caps = cachedCapabilities ?: capabilities().getOrNull()
            if (caps != null && !caps.supportsJobs) {
                throw HermesApiException(
                    HermesErrorKind.UNSUPPORTED_CAPABILITY, 404,
                    "Connected Hermes server does not advertise /v1/jobs.",
                    "خادم هيرمس المتصل لا يدعم واجهة /v1/jobs."
                )
            }
            val base = validatedBaseUrl()
            val req = authorizedBuilder("$base/v1/jobs").get().build()
            restClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) throw mapHttpFailure(resp.code, raw)
                val obj = json.parseToJsonElement(raw).jsonObject
                val arr = (obj["jobs"] as? JsonArray) ?: JsonArray(emptyList())
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    HermesJob(
                        id = (o["id"] as? JsonPrimitive)?.content ?: return@mapNotNull null,
                        name = (o["name"] as? JsonPrimitive)?.content ?: "Unnamed job",
                        schedule = (o["schedule"] as? JsonPrimitive)?.content.orEmpty(),
                        enabled = (o["enabled"] as? JsonPrimitive)?.booleanOrNull ?: true,
                        lastRunAt = (o["last_run_at"] as? JsonPrimitive)?.content,
                        lastStatus = (o["last_status"] as? JsonPrimitive)?.content
                    )
                }
            }
        }.recoverCatching { ex -> throw mapNetworkFailure(ex) }
    }
}
