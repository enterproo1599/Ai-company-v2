package com.example.domain.engine

import com.example.data.room.dao.StorageDao
import com.example.data.room.dao.V6Dao
import com.example.data.room.entity.RuntimeFactsEntity
import com.example.data.room.entity.SettingEntity
import com.example.data.tools.WorkspaceManager
import kotlinx.coroutines.delay
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.longOrNull
import java.io.File
import java.util.concurrent.ConcurrentHashMap

sealed interface KeepaliveResult {
    data class Healthy(val backend: ExecutionBackend) : KeepaliveResult
    data class Recovered(val backend: ExecutionBackend, val detail: String) : KeepaliveResult
    data class Offline(
        val backendName: String,
        val reason: String,
        val logTail: List<String> = emptyList()
    ) : KeepaliveResult
}

data class SmokeCheckItem(
    val label: String,
    val command: String,
    val exitCode: Int,
    val stdout: String,
    val stderr: String,
    val passed: Boolean
)

/**
 * Manages execution backend capability probing (cached 10 min + persisted to Room `runtime_facts`),
 * pre-run & 60s keepalive health checks with single PendingIntent auto-restart recovery,
 * remote workspace mirroring, and the 3-command smoke test (Phase E1, E2, E3, E4).
 */
class RuntimeManager(
    private val backendRouter: ExecutionBackendRouter,
    private val v6Dao: V6Dao? = null,
    private val storageDao: StorageDao? = null,
    private val workspaceRoot: File? = null,
    private val nowProvider: () -> Long = { System.currentTimeMillis() },
    private val restartWaitMs: Long = 1_200L
) {
    companion object {
        const val CACHE_TTL_MS = 10 * 60_000L
        const val KEEPALIVE_INTERVAL_MS = 60_000L
        const val KEY_PROJECT_RUNTIME_PREFIX = "project_runtime_mode_"
        const val KEY_GLOBAL_RUNTIME_MODE = "global_runtime_mode"
        const val KEY_TERMUX_SIDECAR_EXPECTED = "termux_sidecar_expected"
        const val KEY_REMOTE_URL = "remote_runner_url"
        const val KEY_REMOTE_TOKEN_ALIAS = "remote_runner_token"
        const val KEY_REMOTE_PINNED_IP = "remote_runner_pinned_ip"

        val PROBE_COMMAND = """
            echo "__OS__=${'$'}(uname -s 2>/dev/null || echo android)"
            echo "__PY__=${'$'}(python3 --version 2>&1 || true)"
            echo "__NODE__=${'$'}(node --version 2>&1 || true)"
            echo "__GIT__=${'$'}(git --version 2>&1 || true)"
            echo "__PIP__=${'$'}((pip3 --version || pip --version) 2>&1 || true)"
            echo "__DF__=${'$'}(df -Pm . 2>/dev/null | tail -n 1 || true)"
            echo "__NET__=${'$'}( (command -v curl >/dev/null 2>&1 && curl -fsSL --max-time 2 -I https://1.1.1.1 >/dev/null 2>&1 && echo ok) || echo unknown )"
        """.trimIndent()
    }

    private data class CachedEntry(val facts: RuntimeFacts, val probedAt: Long)

    private val cache = ConcurrentHashMap<String, CachedEntry>()
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    fun invalidateCache(backendName: String? = null) {
        if (backendName == null) cache.clear() else cache.remove(backendName)
    }

    suspend fun activeBackendFor(projectId: String?): ExecutionBackend =
        backendRouter.activeBackend(projectId)

    suspend fun getProjectMode(projectId: String?): RuntimeBackendMode {
        val raw = projectId?.let { storageDao?.getSetting("$KEY_PROJECT_RUNTIME_PREFIX$it") }
            ?: storageDao?.getSetting(KEY_GLOBAL_RUNTIME_MODE)
        return RuntimeBackendMode.fromSetting(raw)
    }

    suspend fun setProjectMode(projectId: String?, mode: RuntimeBackendMode) {
        val key = if (projectId.isNullOrBlank()) KEY_GLOBAL_RUNTIME_MODE else "$KEY_PROJECT_RUNTIME_PREFIX$projectId"
        storageDao?.putSetting(SettingEntity(key, mode.settingValue))
    }

    suspend fun probe(
        projectId: String? = null,
        forceRefresh: Boolean = false,
        safetyMode: String = "AUTO",
        maxSteps: Int = 40,
        budgetRemainingUsd: Double? = null
    ): RuntimeFacts {
        val backend = backendRouter.activeBackend(projectId)
        val cacheKey = "${backend.backendName}:${projectId.orEmpty()}"
        val now = nowProvider()
        if (!forceRefresh) {
            cache[cacheKey]?.let { entry ->
                if ((now - entry.probedAt) < CACHE_TTL_MS) {
                    return entry.facts.copy(
                        workspacePath = projectId ?: "solo_workspace",
                        safetyMode = safetyMode,
                        budgetRemainingUsd = budgetRemainingUsd,
                        maxSteps = maxSteps
                    )
                }
            }
        }

        val healthJson = backend.healthCheck().getOrNull().orEmpty()
        val cwd = projectId?.let { workspaceRoot?.let { root -> File(root, "projects/$it").apply { mkdirs() } } }
        val probeExec = backend.exec(PROBE_COMMAND, cwd = cwd, timeoutS = 12)
        val facts = parseProbeOutput(
            backendName = backend.backendName,
            healthRaw = healthJson,
            probeStdout = probeExec.stdout,
            workspacePath = projectId ?: "solo_workspace",
            safetyMode = safetyMode,
            maxSteps = maxSteps,
            budgetRemainingUsd = budgetRemainingUsd
        )
        cache[cacheKey] = CachedEntry(facts, now)
        persistFacts(facts, now)
        return facts
    }

    suspend fun getLastPersistedFacts(backendName: String): RuntimeFactsEntity? =
        runCatching { v6Dao?.getRuntimeFacts(backendName) }.getOrNull()

    fun parseProbeOutput(
        backendName: String,
        healthRaw: String,
        probeStdout: String,
        workspacePath: String = "solo_workspace",
        safetyMode: String = "AUTO",
        maxSteps: Int = 40,
        budgetRemainingUsd: Double? = null
    ): RuntimeFacts {
        val healthObj = runCatching { json.parseToJsonElement(healthRaw) as? JsonObject }.getOrNull()
        val healthOs = (healthObj?.get("os") as? JsonPrimitive)?.content
        val sidecarVer = (healthObj?.get("version") as? JsonPrimitive)?.content
        val healthPy = (healthObj?.get("python") as? JsonPrimitive)?.content?.takeIf { it.isNotBlank() && it != "false" }
        val healthDisk = (healthObj?.get("disk_free_mb") as? JsonPrimitive)?.longOrNull

        val kv = mutableMapOf<String, String>()
        probeStdout.lines().forEach { line ->
            val eq = line.indexOf('=')
            if (eq > 0 && line.startsWith("__")) {
                kv[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
            }
        }

        val os = kv["__OS__"]?.takeIf { it.isNotBlank() }?.lowercase() ?: healthOs ?: "android"
        val py = parseToolVersion(kv["__PY__"], "python") ?: healthPy
        val node = parseToolVersion(kv["__NODE__"], "node")
        val git = parseToolVersion(kv["__GIT__"], "git")
        val pip = parseToolVersion(kv["__PIP__"], "pip")
        val dfMb = parseDfAvailableMb(kv["__DF__"]) ?: healthDisk ?: workspaceRoot?.let {
            runCatching { it.usableSpace / (1024L * 1024L) }.getOrNull()
        }
        val netOk = kv["__NET__"] == "ok" || (healthObj?.get("internet_ok") as? JsonPrimitive)?.booleanOrNull == true

        return RuntimeFacts(
            backendName = backendName,
            pythonVersion = py,
            nodeVersion = node,
            gitVersion = git,
            workspacePath = workspacePath,
            diskFreeMb = dfMb,
            safetyMode = safetyMode,
            budgetRemainingUsd = budgetRemainingUsd,
            maxSteps = maxSteps,
            os = os,
            pipVersion = pip,
            sidecarVersion = sidecarVer,
            internetOk = netOk,
            supportsBackgroundJobs = backendName == "termux_http_sidecar" || backendName == "remote_sidecar"
        )
    }

    private fun parseToolVersion(raw: String?, toolPrefix: String): String? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        val low = text.lowercase()
        val failureTokens = listOf("not found", "inaccessible", "no such file", "error", "command not found", "permission denied")
        if (failureTokens.any { low.contains(it) }) return null
        val match = Regex("""v?(\d+\.\d+(?:\.\d+)?)""").find(text) ?: return null
        val version = match.groupValues[1]
        if (toolPrefix == "pip" && !low.contains("pip")) return null
        return version
    }

    private fun parseDfAvailableMb(raw: String?): Long? {
        val tokens = raw?.trim()?.split(Regex("\\s+")).orEmpty()
        // POSIX df -Pm columns: Filesystem 1024/1M-blocks Used Available Capacity Mounted-on
        if (tokens.size >= 4) {
            return tokens[3].toLongOrNull()
        }
        return null
    }

    private suspend fun persistFacts(facts: RuntimeFacts, now: Long) {
        val dao = v6Dao ?: return
        runCatching {
            dao.upsertRuntimeFacts(
                RuntimeFactsEntity(
                    backend = facts.backendName,
                    os = facts.os,
                    pythonVersion = facts.pythonVersion,
                    nodeVersion = facts.nodeVersion,
                    gitVersion = facts.gitVersion,
                    pipVersion = facts.pipVersion,
                    diskFreeMb = facts.diskFreeMb,
                    sidecarVersion = facts.sidecarVersion,
                    internetOk = facts.internetOk,
                    probedAt = now
                )
            )
        }
    }

    /**
     * Pre-run & 60s keepalive check. If a configured Termux sidecar died, attempts ONE PendingIntent restart.
     * If still down (or remote runner is unreachable), returns Offline so the caller pauses cleanly at checkpoint.
     */
    suspend fun checkOrRecoverKeepalive(
        projectId: String?,
        attemptAutoRestart: Boolean = true
    ): KeepaliveResult {
        val mode = getProjectMode(projectId)
        val sidecarExpected = storageDao?.getSetting(KEY_TERMUX_SIDECAR_EXPECTED) == "true"

        return when (mode) {
            RuntimeBackendMode.SANDBOX -> KeepaliveResult.Healthy(backendRouter.getSandbox())
            RuntimeBackendMode.REMOTE_RUNNER -> checkRemoteKeepalive()
            RuntimeBackendMode.LOCAL_TERMUX -> checkTermuxKeepalive(attemptAutoRestart)
            RuntimeBackendMode.AUTO -> {
                val localSidecar = backendRouter.getLocalSidecar()
                if (localSidecar != null && localSidecar.healthCheck().isSuccess) {
                    return KeepaliveResult.Healthy(localSidecar)
                }
                val remote = backendRouter.getRemoteSidecar()
                if (remote != null && remote.healthCheck().isSuccess) {
                    return KeepaliveResult.Healthy(remote)
                }
                if (sidecarExpected) {
                    return checkTermuxKeepalive(attemptAutoRestart)
                }
                val fallback = backendRouter.activeBackend(projectId)
                KeepaliveResult.Healthy(fallback)
            }
        }
    }

    private suspend fun checkTermuxKeepalive(attemptAutoRestart: Boolean): KeepaliveResult {
        val sidecar = backendRouter.getLocalSidecar()
            ?: return KeepaliveResult.Offline("termux_http_sidecar", "Termux sidecar client is not configured.")
        val firstCheck = sidecar.healthCheck()
        if (firstCheck.isSuccess) return KeepaliveResult.Healthy(sidecar)

        val pending = backendRouter.getPendingIntentBackend()
        if (attemptAutoRestart && pending != null) {
            val piHealth = pending.healthCheck()
            if (piHealth.isSuccess) {
                pending.exec(
                    "if [ -x ~/start_sidecar.sh ]; then nohup ~/start_sidecar.sh >/dev/null 2>&1 & else nohup python3 ~/termux_agent_server.py >> ~/.ai_company_sidecar.log 2>&1 & fi",
                    timeoutS = 8
                )
                if (restartWaitMs > 0) delay(restartWaitMs)
                val secondCheck = sidecar.healthCheck()
                if (secondCheck.isSuccess) {
                    return KeepaliveResult.Recovered(sidecar, "Auto-restarted Termux sidecar via RUN_COMMAND PendingIntent.")
                }
            }
        }
        val tail = sidecar.fetchLogs(25).getOrDefault(emptyList())
        return KeepaliveResult.Offline(
            backendName = sidecar.backendName,
            reason = firstCheck.exceptionOrNull()?.message ?: "Termux sidecar did not respond on /health.",
            logTail = tail
        )
    }

    private suspend fun checkRemoteKeepalive(): KeepaliveResult {
        val remote = backendRouter.getRemoteSidecar()
            ?: return KeepaliveResult.Offline("remote_sidecar", "Remote runner is not configured.")
        val check = remote.healthCheck()
        if (check.isSuccess) return KeepaliveResult.Healthy(remote)
        val tail = remote.fetchLogs(25).getOrDefault(emptyList())
        return KeepaliveResult.Offline(
            backendName = remote.backendName,
            reason = check.exceptionOrNull()?.message ?: "Remote sidecar unreachable.",
            logTail = tail
        )
    }

    /**
     * Mirrors outputs produced on a RemoteSidecarBackend back into the local Room-backed WorkspaceManager (E4).
     */
    suspend fun mirrorRemoteOutputsToLocal(
        projectId: String,
        workspaceManager: WorkspaceManager,
        createdBy: String = "remote_sidecar"
    ): Int {
        val backend = backendRouter.activeBackend(projectId)
        if (backend !is RemoteSidecarBackend) return 0
        val entries = backend.listRemoteFiles(".", recursive = true).getOrNull().orEmpty()
        var pulled = 0
        for (entry in entries) {
            if (entry.isDir || entry.size <= 0L || entry.size > 5 * 1024 * 1024L) continue
            if (entry.path.startsWith(".runs/") || entry.path.startsWith(".checkpoints/")) continue
            val content = backend.readRemoteFile(entry.path).getOrNull() ?: continue
            val mime = guessMime(entry.path)
            workspaceManager.writeFile(
                projectId = projectId,
                taskId = null,
                relativePath = entry.path,
                mime = mime,
                bytes = content.bytes,
                createdBy = createdBy,
                validateOutput = false
            )
            pulled++
        }
        return pulled
    }

    /**
     * Runs the 3-command smoke test required by Phase E2.
     */
    suspend fun runSmokeTest(projectId: String? = null): List<SmokeCheckItem> {
        val backend = backendRouter.activeBackend(projectId)
        val cwd = projectId?.let { workspaceRoot?.let { root -> File(root, "projects/$it").apply { mkdirs() } } }
        val checks = listOf(
            "Python 3" to """python3 -c "print(1+1)" """,
            "Git" to "git --version",
            "Write/Read File" to """sh -c "printf 'smoke_ok' > .ai_smoke_test.tmp && cat .ai_smoke_test.tmp && rm -f .ai_smoke_test.tmp" """
        )
        return checks.map { (label, cmd) ->
            val cleanCmd = cmd.trim()
            val res = backend.exec(cleanCmd, cwd = cwd, timeoutS = 15)
            val ok = when (label) {
                "Python 3" -> res.exitCode == 0 && res.stdout.trim() == "2"
                "Write/Read File" -> res.exitCode == 0 && res.stdout.trim().contains("smoke_ok")
                else -> res.exitCode == 0 && res.stdout.isNotBlank()
            }
            SmokeCheckItem(
                label = label,
                command = cleanCmd,
                exitCode = res.exitCode,
                stdout = res.stdout.trim(),
                stderr = res.stderr.trim(),
                passed = ok
            )
        }
    }

    private fun guessMime(path: String): String = when (path.substringAfterLast('.', "").lowercase()) {
        "py", "js", "ts", "kt", "txt", "log" -> "text/plain"
        "md" -> "text/markdown"
        "json" -> "application/json"
        "csv" -> "text/csv"
        "html" -> "text/html"
        "pdf" -> "application/pdf"
        else -> "application/octet-stream"
    }
}
