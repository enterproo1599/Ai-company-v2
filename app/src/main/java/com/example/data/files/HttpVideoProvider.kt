package com.example.data.files

import com.example.data.room.dao.ProviderDao
import com.example.data.room.entity.ProviderEntity
import com.example.data.security.KeyVault
import com.example.domain.models.ProviderType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/**
 * HTTP adapter for external video generation endpoints configured under ProviderType.VIDEO_ENDPOINT.
 * Supports OpenAI-style / REST job submission, polling, and binary download.
 */
class HttpVideoProvider(
    private val providerDao: ProviderDao,
    private val keyVault: KeyVault,
    private val httpClient: OkHttpClient
) : VideoProvider {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val jobUrls = ConcurrentHashMap<String, String>()
    private val cachedProviderNames = ConcurrentHashMap<String, String>()

    override val id: String = "http_video_provider"
    override val name: String
        get() = cachedProviderNames["active"] ?: "External Video Endpoint"

    private suspend fun activeProvider(): Pair<ProviderEntity, String?>? {
        val provider = providerDao.getAllProviders()
            .firstOrNull { it.enabled && it.type == ProviderType.VIDEO_ENDPOINT }
            ?: return null
        cachedProviderNames["active"] = provider.name
        val key = keyVault.getKey(provider.keyAlias)?.takeIf { it.isNotBlank() }
        return provider to key
    }

    override suspend fun isConfigured(): Boolean = withContext(Dispatchers.IO) {
        activeProvider() != null
    }

    suspend fun testEndpoint(provider: ProviderEntity): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val apiKey = keyVault.getKey(provider.keyAlias)?.takeIf { it.isNotBlank() }
            val probeUrl = buildEndpointUrl(provider.baseUrl, "/v1/models")
            val req = Request.Builder()
                .url(probeUrl)
                .apply {
                    if (!apiKey.isNullOrBlank()) {
                        header("Authorization", "Bearer $apiKey")
                    }
                }
                .get()
                .build()
            httpClient.newCall(req).execute().use { resp ->
                when (resp.code) {
                    401, 403 -> throw IOException("Authentication failed (${resp.code})")
                    429 -> throw IOException("Rate limited (429)")
                    in 200..299, 404, 405 -> "Video endpoint reachable (${resp.code})"
                    else -> throw IOException("Video endpoint error (${resp.code})")
                }
            }
        }
    }

    override suspend fun submit(request: VideoGenerationRequest): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val (provider, apiKey) = activeProvider()
                ?: throw IllegalStateException("No enabled VIDEO_ENDPOINT provider configured.")
            val endpoint = buildEndpointUrl(provider.baseUrl, "/v1/video/generations")
            val payload = buildJsonObject {
                put("prompt", request.prompt)
                put("duration_seconds", request.durationSeconds)
                put("aspect_ratio", request.aspectRatio)
                put("style", request.style)
            }.toString()

            val httpReq = Request.Builder()
                .url(endpoint)
                .apply {
                    if (!apiKey.isNullOrBlank()) {
                        header("Authorization", "Bearer $apiKey")
                    }
                }
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build()

            httpClient.newCall(httpReq).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Video submit failed (${resp.code}): ${rawBody.take(240)}")
                }
                val obj = runCatching { json.parseToJsonElement(rawBody).jsonObject }.getOrNull()
                    ?: throw IOException("Video endpoint returned invalid JSON.")
                val jobId = obj.stringField("id")
                    ?: obj.stringField("jobId")
                    ?: obj.stringField("task_id")
                    ?: throw IOException("Video endpoint response missing job id.")
                obj.stringField("downloadUrl")?.let { jobUrls[jobId] = it }
                obj.stringField("download_url")?.let { jobUrls[jobId] = it }
                obj.stringField("video_url")?.let { jobUrls[jobId] = it }
                jobId
            }
        }
    }

    override suspend fun poll(jobId: String): Result<VideoJobStatus> = withContext(Dispatchers.IO) {
        runCatching {
            val (provider, apiKey) = activeProvider()
                ?: throw IllegalStateException("No enabled VIDEO_ENDPOINT provider configured.")
            val url = buildEndpointUrl(provider.baseUrl, "/v1/video/generations/$jobId")
            val req = Request.Builder()
                .url(url)
                .apply {
                    if (!apiKey.isNullOrBlank()) {
                        header("Authorization", "Bearer $apiKey")
                    }
                }
                .get()
                .build()

            httpClient.newCall(req).execute().use { resp ->
                val rawBody = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw IOException("Video poll failed (${resp.code}): ${rawBody.take(200)}")
                }
                val obj = json.parseToJsonElement(rawBody).jsonObject
                val statusStr = (obj.stringField("status") ?: obj.stringField("state") ?: "pending").lowercase()
                val state = when {
                    statusStr in listOf("completed", "succeeded", "done", "ready") -> VideoJobState.COMPLETED
                    statusStr in listOf("failed", "error", "cancelled") -> VideoJobState.FAILED
                    statusStr in listOf("processing", "in_progress", "running") -> VideoJobState.PROCESSING
                    else -> VideoJobState.PENDING
                }
                val dlUrl = obj.stringField("downloadUrl")
                    ?: obj.stringField("download_url")
                    ?: obj.stringField("video_url")
                    ?: obj.stringField("url")
                if (!dlUrl.isNullOrBlank()) {
                    jobUrls[jobId] = dlUrl
                }
                val progress = obj["progress"]?.jsonPrimitive?.intOrNull
                    ?: obj["progressPercent"]?.jsonPrimitive?.intOrNull
                    ?: if (state == VideoJobState.COMPLETED) 100 else 0
                val err = obj.stringField("error") ?: obj.stringField("errorMessage")
                VideoJobStatus(
                    jobId = jobId,
                    state = state,
                    progressPercent = progress,
                    downloadUrl = dlUrl,
                    errorMessage = err
                )
            }
        }
    }

    override suspend fun download(jobId: String): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val (provider, apiKey) = activeProvider()
                ?: throw IllegalStateException("No enabled VIDEO_ENDPOINT provider configured.")
            val targetUrl = jobUrls[jobId]
                ?: poll(jobId).getOrNull()?.downloadUrl
                ?: buildEndpointUrl(provider.baseUrl, "/v1/video/generations/$jobId/content")

            val req = Request.Builder()
                .url(targetUrl)
                .apply {
                    if (!apiKey.isNullOrBlank() && targetUrl.startsWith(provider.baseUrl.trimEnd('/'))) {
                        header("Authorization", "Bearer $apiKey")
                    }
                }
                .get()
                .build()

            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) {
                    throw IOException("Video download failed (${resp.code})")
                }
                val bytes = resp.body?.bytes() ?: ByteArray(0)
                require(bytes.isNotEmpty()) { "Downloaded video file is empty." }
                bytes
            }
        }
    }

    private fun JsonObject.stringField(key: String): String? =
        runCatching { this[key]?.jsonPrimitive?.content?.takeIf { it.isNotBlank() } }.getOrNull()

    companion object {
        fun buildEndpointUrl(baseUrl: String, pathSuffix: String): String {
            val cleanBase = baseUrl.trim().trimEnd('/')
            return if (cleanBase.endsWith("/v1") && pathSuffix.startsWith("/v1")) {
                cleanBase + pathSuffix.removePrefix("/v1")
            } else {
                cleanBase + pathSuffix
            }
        }
    }
}
