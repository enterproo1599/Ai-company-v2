package com.example.domain.engine

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.util.Base64
import androidx.core.content.ContextCompat
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

@Serializable
data class ExecResult(
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val durationMs: Long,
    val backend: String,
    val timedOut: Boolean = false
)

@Serializable
data class JobHandle(
    val jobId: String,
    val backend: String
)

@Serializable
data class JobChunk(
    val jobId: String,
    val chunk: String,
    val nextOffset: Int,
    val done: Boolean,
    val exitCode: Int? = null
)

@Serializable
data class RemoteFileEntry(
    val name: String,
    val path: String,
    val isDir: Boolean = false,
    val size: Long = 0L,
    val mtime: Long = 0L
)

@Serializable
data class RemoteFileContent(
    val path: String,
    val size: Long,
    val sha256: String,
    val bytes: ByteArray
)

@Serializable
data class RemoteFsPutResult(
    val ok: Boolean,
    val path: String,
    val size: Long,
    val sha256: String
)

enum class RuntimeBackendMode(val settingValue: String) {
    AUTO("AUTO"),
    LOCAL_TERMUX("LOCAL_TERMUX"),
    REMOTE_RUNNER("REMOTE_RUNNER"),
    SANDBOX("SANDBOX");

    companion object {
        fun fromSetting(raw: String?): RuntimeBackendMode =
            entries.firstOrNull { it.settingValue.equals(raw?.trim(), ignoreCase = true) } ?: AUTO
    }
}

interface ExecutionBackend {
    val backendName: String
    val capabilitiesNote: String
    suspend fun healthCheck(): Result<String>
    suspend fun exec(cmd: String, cwd: File? = null, timeoutS: Int = 120): ExecResult
    suspend fun startJob(cmd: String, cwd: File? = null): Result<JobHandle>
    suspend fun readJob(handle: JobHandle, sinceOffset: Int = 0): Result<JobChunk>
    suspend fun killJob(handle: JobHandle): Result<Boolean>
}

interface SidecarLogAndFsCapable {
    suspend fun fetchLogs(lines: Int = 100): Result<List<String>>
    suspend fun listRemoteFiles(relPath: String = ".", recursive: Boolean = false): Result<List<RemoteFileEntry>>
    suspend fun readRemoteFile(relPath: String): Result<RemoteFileContent>
    suspend fun writeRemoteFile(relPath: String, bytes: ByteArray): Result<RemoteFsPutResult>
}

/**
 * Primary backend: local Termux HTTP sidecar (termux_agent_server.py) on 127.0.0.1:8643.
 */
open class TermuxHttpSidecarBackend(
    private val httpClient: OkHttpClient,
    protected val baseUrlProvider: suspend () -> String = { "http://127.0.0.1:8643" },
    protected val bearerTokenProvider: suspend () -> String? = { null },
    override val backendName: String = "termux_http_sidecar",
    override val capabilitiesNote: String = "Full Termux environment (python, node, git, bash, background jobs, real exit codes)."
) : ExecutionBackend, SidecarLogAndFsCapable {
    protected val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val mediaJson = "application/json; charset=utf-8".toMediaType()

    protected open suspend fun validateEndpoint(baseUrl: String): String? = null

    override suspend fun healthCheck(): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val req = Request.Builder().url("$base/health").get().build()
            httpClient.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
        }
    }

    override suspend fun exec(cmd: String, cwd: File?, timeoutS: Int): ExecResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val safeTimeout = timeoutS.coerceIn(1, 600)
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val token = bearerTokenProvider()?.trim()
            val bodyJson = JsonObject(
                buildMap {
                    put("command", JsonPrimitive(cmd))
                    put("timeout_s", JsonPrimitive(safeTimeout))
                    if (cwd != null) put("cwd", JsonPrimitive(cwd.absolutePath))
                }
            ).toString()
            val reqBuilder = Request.Builder()
                .url("$base/exec")
                .post(bodyJson.toRequestBody(mediaJson))
            if (!token.isNullOrEmpty()) reqBuilder.header("Authorization", "Bearer $token")
            val callClient = httpClient.newBuilder()
                .callTimeout((safeTimeout + 10).toLong(), TimeUnit.SECONDS)
                .readTimeout((safeTimeout + 10).toLong(), TimeUnit.SECONDS)
                .build()
            callClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    return@runCatching ExecResult(-1, "", "Sidecar HTTP ${resp.code}: $raw", System.currentTimeMillis() - t0, backendName)
                }
                val obj = json.parseToJsonElement(raw) as? JsonObject
                ExecResult(
                    exitCode = (obj?.get("exit_code") as? JsonPrimitive)?.intOrNull ?: -1,
                    stdout = (obj?.get("stdout") as? JsonPrimitive)?.content.orEmpty(),
                    stderr = (obj?.get("stderr") as? JsonPrimitive)?.content.orEmpty(),
                    durationMs = (obj?.get("duration_ms") as? JsonPrimitive)?.longOrNull ?: (System.currentTimeMillis() - t0),
                    backend = backendName,
                    timedOut = (obj?.get("timed_out") as? JsonPrimitive)?.booleanOrNull == true
                )
            }
        }.getOrElse { ex ->
            ExecResult(-1, "", "$backendName unreachable: ${ex.message}", System.currentTimeMillis() - t0, backendName)
        }
    }

    override suspend fun startJob(cmd: String, cwd: File?): Result<JobHandle> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val token = bearerTokenProvider()?.trim()
            val bodyJson = JsonObject(
                buildMap {
                    put("command", JsonPrimitive(cmd))
                    if (cwd != null) put("cwd", JsonPrimitive(cwd.absolutePath))
                }
            ).toString()
            val reqBuilder = Request.Builder().url("$base/jobs").post(bodyJson.toRequestBody(mediaJson))
            if (!token.isNullOrEmpty()) reqBuilder.header("Authorization", "Bearer $token")
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Sidecar HTTP ${resp.code}: $raw")
                val obj = json.parseToJsonElement(raw) as? JsonObject
                val id = (obj?.get("job_id") as? JsonPrimitive)?.content ?: error("Missing job_id")
                JobHandle(id, backendName)
            }
        }
    }

    override suspend fun readJob(handle: JobHandle, sinceOffset: Int): Result<JobChunk> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val token = bearerTokenProvider()?.trim()
            val reqBuilder = Request.Builder().url("$base/jobs/${handle.jobId}?since=${sinceOffset.coerceAtLeast(0)}").get()
            if (!token.isNullOrEmpty()) reqBuilder.header("Authorization", "Bearer $token")
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Sidecar HTTP ${resp.code}: $raw")
                val obj = json.parseToJsonElement(raw) as? JsonObject
                JobChunk(
                    jobId = handle.jobId,
                    chunk = (obj?.get("chunk") as? JsonPrimitive)?.content.orEmpty(),
                    nextOffset = (obj?.get("next_offset") as? JsonPrimitive)?.intOrNull ?: sinceOffset,
                    done = (obj?.get("done") as? JsonPrimitive)?.booleanOrNull == true,
                    exitCode = (obj?.get("exit_code") as? JsonPrimitive)?.intOrNull
                )
            }
        }
    }

    override suspend fun killJob(handle: JobHandle): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val token = bearerTokenProvider()?.trim()
            val reqBuilder = Request.Builder().url("$base/jobs/${handle.jobId}").delete()
            if (!token.isNullOrEmpty()) reqBuilder.header("Authorization", "Bearer $token")
            httpClient.newCall(reqBuilder.build()).execute().use { resp -> resp.isSuccessful }
        }
    }

    override suspend fun fetchLogs(lines: Int): Result<List<String>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val token = bearerTokenProvider()?.trim()
            val reqBuilder = Request.Builder().url("$base/logs?lines=${lines.coerceIn(1, 500)}").get()
            if (!token.isNullOrEmpty()) reqBuilder.header("Authorization", "Bearer $token")
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Sidecar HTTP ${resp.code}: $raw")
                val obj = json.parseToJsonElement(raw) as? JsonObject
                val arr = obj?.get("lines") as? JsonArray ?: JsonArray(emptyList())
                arr.mapNotNull { (it as? JsonPrimitive)?.content }
            }
        }
    }

    override suspend fun listRemoteFiles(relPath: String, recursive: Boolean): Result<List<RemoteFileEntry>> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val token = bearerTokenProvider()?.trim()
            val enc = URLEncoder.encode(relPath, "UTF-8")
            val reqBuilder = Request.Builder().url("$base/fs/ls?path=$enc&recursive=$recursive").get()
            if (!token.isNullOrEmpty()) reqBuilder.header("Authorization", "Bearer $token")
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Sidecar HTTP ${resp.code}: $raw")
                val obj = json.parseToJsonElement(raw) as? JsonObject
                val arr = obj?.get("entries") as? JsonArray ?: JsonArray(emptyList())
                arr.mapNotNull { el ->
                    val o = el as? JsonObject ?: return@mapNotNull null
                    RemoteFileEntry(
                        name = (o["name"] as? JsonPrimitive)?.content.orEmpty(),
                        path = (o["path"] as? JsonPrimitive)?.content.orEmpty(),
                        isDir = (o["is_dir"] as? JsonPrimitive)?.booleanOrNull == true,
                        size = (o["size"] as? JsonPrimitive)?.longOrNull ?: 0L,
                        mtime = (o["mtime"] as? JsonPrimitive)?.longOrNull ?: 0L
                    )
                }
            }
        }
    }

    override suspend fun readRemoteFile(relPath: String): Result<RemoteFileContent> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val token = bearerTokenProvider()?.trim()
            val enc = URLEncoder.encode(relPath, "UTF-8")
            val reqBuilder = Request.Builder().url("$base/fs/get?path=$enc").get()
            if (!token.isNullOrEmpty()) reqBuilder.header("Authorization", "Bearer $token")
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Sidecar HTTP ${resp.code}: $raw")
                val obj = json.parseToJsonElement(raw) as? JsonObject ?: error("Invalid JSON")
                val b64 = (obj["content_b64"] as? JsonPrimitive)?.content.orEmpty()
                RemoteFileContent(
                    path = (obj["path"] as? JsonPrimitive)?.content ?: relPath,
                    size = (obj["size"] as? JsonPrimitive)?.longOrNull ?: 0L,
                    sha256 = (obj["sha256"] as? JsonPrimitive)?.content.orEmpty(),
                    bytes = Base64.decode(b64, Base64.DEFAULT)
                )
            }
        }
    }

    override suspend fun writeRemoteFile(relPath: String, bytes: ByteArray): Result<RemoteFsPutResult> = withContext(Dispatchers.IO) {
        runCatching {
            val base = baseUrlProvider().trimEnd('/')
            validateEndpoint(base)?.let { error(it) }
            val token = bearerTokenProvider()?.trim()
            val b64 = Base64.encodeToString(bytes, Base64.NO_WRAP)
            val bodyJson = JsonObject(
                mapOf(
                    "path" to JsonPrimitive(relPath),
                    "content_b64" to JsonPrimitive(b64),
                    "mkdirs" to JsonPrimitive(true)
                )
            ).toString()
            val reqBuilder = Request.Builder().url("$base/fs/put").put(bodyJson.toRequestBody(mediaJson))
            if (!token.isNullOrEmpty()) reqBuilder.header("Authorization", "Bearer $token")
            httpClient.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("Sidecar HTTP ${resp.code}: $raw")
                val obj = json.parseToJsonElement(raw) as? JsonObject ?: error("Invalid JSON")
                RemoteFsPutResult(
                    ok = (obj["ok"] as? JsonPrimitive)?.booleanOrNull == true,
                    path = (obj["path"] as? JsonPrimitive)?.content ?: relPath,
                    size = (obj["size"] as? JsonPrimitive)?.longOrNull ?: bytes.size.toLong(),
                    sha256 = (obj["sha256"] as? JsonPrimitive)?.content.orEmpty()
                )
            }
        }
    }
}

/**
 * Remote runner backend (VPS/Docker/home PC, Phase E4).
 * Enforces HTTPS for all public hosts; permits http:// strictly for localhost/LAN with an explicit warning.
 */
class RemoteSidecarBackend(
    httpClient: OkHttpClient,
    baseUrlProvider: suspend () -> String,
    bearerTokenProvider: suspend () -> String? = { null },
    private val pinnedIpProvider: suspend () -> String? = { null }
) : TermuxHttpSidecarBackend(
    httpClient = httpClient,
    baseUrlProvider = baseUrlProvider,
    bearerTokenProvider = bearerTokenProvider,
    backendName = "remote_sidecar",
    capabilitiesNote = "Remote VPS/Docker/PC execution sidecar (HTTPS + bearer auth + workspace mirroring)."
) {
    override suspend fun validateEndpoint(baseUrl: String): String? {
        if (baseUrl.isBlank()) return "Remote runner URL is not configured."
        val status = ProviderUrlValidator.validateBaseUrl(baseUrl)
        if (status == UrlValidationStatus.INVALID_URL) return "Invalid remote runner URL: '$baseUrl'."
        if (status == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
            return "HTTPS required for non-LAN remote runner host '$baseUrl'."
        }
        val expectedIp = pinnedIpProvider()?.trim()?.takeIf { it.isNotEmpty() }
        if (expectedIp != null) {
            val host = baseUrl.toHttpUrlOrNull()?.host ?: return "Invalid URL host."
            val resolved = runCatching {
                java.net.InetAddress.getAllByName(host).map { it.hostAddress }
            }.getOrDefault(emptyList())
            if (expectedIp !in resolved && host != expectedIp) {
                return "Remote runner IP pinning mismatch: expected $expectedIp, resolved $resolved."
            }
        }
        return null
    }
}

/**
 * BroadcastReceiver capturing real stdout/stderr/exitCode from Termux RUN_COMMAND PendingIntent callbacks.
 */
class TermuxCommandResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context?, intent: Intent?) {
        val reqId = intent?.getStringExtra(EXTRA_REQUEST_ID) ?: return
        val bundle: Bundle = intent.getBundleExtra("result") ?: Bundle()
        val result = ExecResult(
            exitCode = bundle.getInt("exitCode", -1),
            stdout = bundle.getString("stdout").orEmpty(),
            stderr = bundle.getString("stderr").orEmpty(),
            durationMs = 0L,
            backend = "termux_pending_intent"
        )
        pendingRequests.remove(reqId)?.complete(result)
    }

    companion object {
        const val ACTION_TERMUX_RESULT = "com.example.TERMUX_COMMAND_RESULT"
        const val EXTRA_REQUEST_ID = "ai_company_request_id"
        internal val pendingRequests = ConcurrentHashMap<String, CompletableDeferred<ExecResult>>()
    }
}

/**
 * Secondary backend: Termux RUN_COMMAND using mutable PendingIntent result correlation.
 */
open class TermuxPendingIntentBackend(
    private val context: Context
) : ExecutionBackend {
    override val backendName = "termux_pending_intent"
    override val capabilitiesNote = "Termux RUN_COMMAND intent with PendingIntent result correlation. Requires Termux permission + allow-external-apps=true."

    open override suspend fun healthCheck(): Result<String> = runCatching {
        val pm = context.packageManager
        val installed = runCatching { pm.getPackageInfo("com.termux", 0) }.isSuccess
        if (!installed) error("Termux (com.termux) is not installed.")
        val granted = ContextCompat.checkSelfPermission(context, "com.termux.permission.RUN_COMMAND") ==
            android.content.pm.PackageManager.PERMISSION_GRANTED
        if (!granted) error("Missing permission com.termux.permission.RUN_COMMAND.")
        "Termux installed and RUN_COMMAND permission granted."
    }

    open override suspend fun exec(cmd: String, cwd: File?, timeoutS: Int): ExecResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val reqId = UUID.randomUUID().toString()
        val deferred = CompletableDeferred<ExecResult>()
        TermuxCommandResultReceiver.pendingRequests[reqId] = deferred

        val receiver = TermuxCommandResultReceiver()
        val filter = IntentFilter(TermuxCommandResultReceiver.ACTION_TERMUX_RESULT)
        val registered = runCatching {
            ContextCompat.registerReceiver(context, receiver, filter, ContextCompat.RECEIVER_EXPORTED)
            true
        }.getOrDefault(false)

        try {
            val resultIntent = Intent(TermuxCommandResultReceiver.ACTION_TERMUX_RESULT).apply {
                setPackage(context.packageName)
                putExtra(TermuxCommandResultReceiver.EXTRA_REQUEST_ID, reqId)
            }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                PendingIntent.FLAG_MUTABLE
            } else 0
            val pending = PendingIntent.getBroadcast(context, reqId.hashCode(), resultIntent, flags)

            val launchIntent = Intent("com.termux.RUN_COMMAND").apply {
                setClassName("com.termux", "com.termux.app.RunCommandService")
                putExtra("com.termux.RUN_COMMAND_PATH", "/data/data/com.termux/files/usr/bin/bash")
                putExtra("com.termux.RUN_COMMAND_ARGUMENTS", arrayOf("-lc", cmd))
                if (cwd != null) putExtra("com.termux.RUN_COMMAND_WORKDIR", cwd.absolutePath)
                putExtra("com.termux.RUN_COMMAND_BACKGROUND", true)
                putExtra("com.termux.RUN_COMMAND_PENDING_INTENT", pending)
            }
            val started = runCatching { context.startService(launchIntent) }
            if (started.isFailure) {
                return@withContext ExecResult(
                    -1, "",
                    "Failed to dispatch Termux RUN_COMMAND: ${started.exceptionOrNull()?.message}. Ensure com.termux.permission.RUN_COMMAND is granted and allow-external-apps=true in ~/.termux/termux.properties.",
                    System.currentTimeMillis() - t0, backendName
                )
            }
            val awaited = withTimeoutOrNull((timeoutS.coerceIn(1, 300) * 1000L)) { deferred.await() }
            awaited?.copy(durationMs = System.currentTimeMillis() - t0)
                ?: ExecResult(
                    -1, "",
                    "Termux RUN_COMMAND timed out after ${timeoutS}s. Verify allow-external-apps=true in ~/.termux/termux.properties or start the Termux HTTP sidecar.",
                    System.currentTimeMillis() - t0, backendName, timedOut = true
                )
        } finally {
            TermuxCommandResultReceiver.pendingRequests.remove(reqId)
            if (registered) runCatching { context.unregisterReceiver(receiver) }
        }
    }

    override suspend fun startJob(cmd: String, cwd: File?): Result<JobHandle> =
        Result.failure(UnsupportedOperationException("Background jobs require Termux HTTP sidecar."))
    override suspend fun readJob(handle: JobHandle, sinceOffset: Int): Result<JobChunk> =
        Result.failure(UnsupportedOperationException("Background jobs require Termux HTTP sidecar."))
    override suspend fun killJob(handle: JobHandle): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Background jobs require Termux HTTP sidecar."))
}

/**
 * Last-resort backend: app sandbox sh/ProcessBuilder with bounded timeout, background stream readers,
 * and destroyForcibly(). Honestly reports that python/node/git are NOT available.
 */
class InternalSandboxBackend(
    private val defaultWorkDir: File? = null
) : ExecutionBackend {
    override val backendName = "internal_sandbox"
    override val capabilitiesNote = "Android app sandbox shell only (NO python, NO node, NO git). Set up Termux HTTP sidecar or Remote Runner for full runtime."

    override suspend fun healthCheck(): Result<String> = Result.success(capabilitiesNote)

    override suspend fun exec(cmd: String, cwd: File?, timeoutS: Int): ExecResult = withContext(Dispatchers.IO) {
        val t0 = System.currentTimeMillis()
        val safeTimeout = timeoutS.coerceIn(1, 300)
        val effectiveCwd = cwd?.takeIf { it.exists() && it.isDirectory }
            ?: defaultWorkDir?.apply { mkdirs() }
        val stdoutBuf = StringBuilder()
        val stderrBuf = StringBuilder()
        var proc: Process? = null
        try {
            val shellBin = if (File("/system/bin/sh").exists()) "/system/bin/sh" else "/bin/sh"
            val pb = ProcessBuilder(shellBin, "-c", cmd)
            if (effectiveCwd != null) pb.directory(effectiveCwd)
            proc = pb.start()
            val p = proc
            val outThread = Thread {
                runCatching { p.inputStream.bufferedReader().forEachLine { synchronized(stdoutBuf) { stdoutBuf.appendLine(it) } } }
            }.apply { isDaemon = true; start() }
            val errThread = Thread {
                runCatching { p.errorStream.bufferedReader().forEachLine { synchronized(stderrBuf) { stderrBuf.appendLine(it) } } }
            }.apply { isDaemon = true; start() }

            val finished = p.waitFor(safeTimeout.toLong(), TimeUnit.SECONDS)
            if (!finished) {
                p.destroyForcibly()
                p.waitFor(2, TimeUnit.SECONDS)
            }
            outThread.join(2_000)
            errThread.join(2_000)
            val exitCode = if (finished) p.exitValue() else -1
            ExecResult(
                exitCode = exitCode,
                stdout = stdoutBuf.toString().trimEnd(),
                stderr = if (!finished) "${stderrBuf.toString().trimEnd()}\n[Timed out after ${safeTimeout}s and killed]".trim() else stderrBuf.toString().trimEnd(),
                durationMs = (System.currentTimeMillis() - t0).coerceAtLeast(0L),
                backend = backendName,
                timedOut = !finished
            )
        } catch (ex: Exception) {
            proc?.destroyForcibly()
            ExecResult(-1, stdoutBuf.toString(), ex.message ?: ex::class.simpleName.orEmpty(), System.currentTimeMillis() - t0, backendName)
        }
    }

    override suspend fun startJob(cmd: String, cwd: File?): Result<JobHandle> =
        Result.failure(UnsupportedOperationException("Background jobs require Termux or Remote HTTP sidecar ($capabilitiesNote)"))
    override suspend fun readJob(handle: JobHandle, sinceOffset: Int): Result<JobChunk> =
        Result.failure(UnsupportedOperationException("Background jobs require Termux or Remote HTTP sidecar."))
    override suspend fun killJob(handle: JobHandle): Result<Boolean> =
        Result.failure(UnsupportedOperationException("Background jobs require Termux or Remote HTTP sidecar."))
}

/**
 * Selects the best reachable backend in order or per project mode:
 * RemoteSidecar -> Termux HTTP sidecar -> Termux PendingIntent -> InternalSandbox.
 */
class ExecutionBackendRouter(
    private val sidecar: TermuxHttpSidecarBackend?,
    private val pendingIntentBackend: TermuxPendingIntentBackend?,
    private val sandbox: InternalSandboxBackend,
    private val remoteSidecar: RemoteSidecarBackend? = null,
    private val projectModeProvider: suspend (String?) -> RuntimeBackendMode = { RuntimeBackendMode.AUTO }
) {
    suspend fun selectedMode(projectId: String? = null): RuntimeBackendMode = projectModeProvider(projectId)

    suspend fun activeBackend(projectId: String? = null): ExecutionBackend {
        return when (selectedMode(projectId)) {
            RuntimeBackendMode.SANDBOX -> sandbox
            RuntimeBackendMode.REMOTE_RUNNER -> {
                if (remoteSidecar != null && remoteSidecar.healthCheck().isSuccess) remoteSidecar else sandbox
            }
            RuntimeBackendMode.LOCAL_TERMUX -> {
                if (sidecar != null && sidecar.healthCheck().isSuccess) return sidecar
                if (pendingIntentBackend != null && pendingIntentBackend.healthCheck().isSuccess) return pendingIntentBackend
                sandbox
            }
            RuntimeBackendMode.AUTO -> {
                if (sidecar != null && sidecar.healthCheck().isSuccess) return sidecar
                if (remoteSidecar != null && remoteSidecar.healthCheck().isSuccess) return remoteSidecar
                if (pendingIntentBackend != null && pendingIntentBackend.healthCheck().isSuccess) return pendingIntentBackend
                sandbox
            }
        }
    }

    fun getLocalSidecar(): TermuxHttpSidecarBackend? = sidecar
    fun getRemoteSidecar(): RemoteSidecarBackend? = remoteSidecar
    fun getPendingIntentBackend(): TermuxPendingIntentBackend? = pendingIntentBackend
    fun getSandbox(): InternalSandboxBackend = sandbox
}
