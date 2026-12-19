package com.example.domain.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class TraceUsage(
    val inTokens: Int = 0,
    val outTokens: Int = 0,
    val cacheReadTokens: Int = 0,
    val cacheWriteTokens: Int = 0,
    val costUsd: Double = 0.0
)

@Serializable
data class TraceToolCall(
    val id: String,
    val name: String,
    val argsSummary: String
)

@Serializable
data class TraceToolResult(
    val toolCallId: String,
    val name: String,
    val success: Boolean,
    val preview: String,
    val offloadedPath: String? = null,
    val durationMs: Long = 0L
)

@Serializable
data class TraceStepEntry(
    val t: Long,
    val step: Int,
    val role: String, // assistant | tool | hook | system | aux
    val engine: String = "native",
    val text: String? = null,
    val toolCalls: List<TraceToolCall> = emptyList(),
    val toolResults: List<TraceToolResult> = emptyList(),
    val hookVerdicts: List<String> = emptyList(),
    val toolsSentCount: Int = 0,
    val toolsSentNames: List<String> = emptyList(),
    val usage: TraceUsage = TraceUsage(),
    val ms: Long = 0L
)

/**
 * Appends structured, secret-redacted JSONL traces to `<workspace>/.runs/<runId>/run_trace.jsonl`
 * and offloads large tool outputs (> 4,000 chars) to sibling files.
 */
class TraceRecorder(
    private val workspaceRoot: File?
) {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun runDir(runId: String): File? {
        val root = workspaceRoot ?: return null
        val safeRun = runId.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(80)
        return File(root, ".runs/$safeRun").apply { mkdirs() }
    }

    fun traceFile(runId: String): File? = runDir(runId)?.let { File(it, "run_trace.jsonl") }

    fun appendStep(runId: String, entry: TraceStepEntry): File? {
        val dir = runDir(runId) ?: return null
        val file = File(dir, "run_trace.jsonl")
        val isNewRun = !file.exists()
        val sanitizedEntry = sanitizeEntry(dir, entry)
        val line = json.encodeToString(sanitizedEntry)
        runCatching { file.appendText("$line\n") }
        if (isNewRun) {
            rotateTraces(MAX_KEPT_RUNS)
        }
        return file
    }

    /** Deletes oldest `.runs/<runId>` directories beyond [keepLast] (default 50). */
    fun rotateTraces(keepLast: Int = MAX_KEPT_RUNS): Int {
        val root = workspaceRoot ?: return 0
        val runsDir = File(root, ".runs")
        if (!runsDir.exists() || !runsDir.isDirectory) return 0
        val dirs = runsDir.listFiles()
            ?.filter { it.isDirectory }
            ?.sortedByDescending { it.lastModified() }
            .orEmpty()
        val safeKeep = keepLast.coerceAtLeast(1)
        if (dirs.size <= safeKeep) return 0
        var removed = 0
        dirs.drop(safeKeep).forEach { oldDir ->
            if (runCatching { oldDir.deleteRecursively() }.getOrDefault(false)) {
                removed++
            }
        }
        return removed
    }

    fun readTrace(runId: String): List<TraceStepEntry> {
        val file = traceFile(runId) ?: return emptyList()
        if (!file.exists()) return emptyList()
        return runCatching {
            file.readLines()
                .filter { it.isNotBlank() }
                .mapNotNull { line -> runCatching { json.decodeFromString<TraceStepEntry>(line) }.getOrNull() }
        }.getOrDefault(emptyList())
    }

    fun listRunIds(limit: Int = 50): List<String> {
        val root = workspaceRoot ?: return emptyList()
        val runsDir = File(root, ".runs")
        if (!runsDir.exists()) return emptyList()
        return runsDir.listFiles()
            ?.filter { it.isDirectory && File(it, "run_trace.jsonl").exists() }
            ?.sortedByDescending { it.lastModified() }
            ?.take(limit)
            ?.map { it.name }
            .orEmpty()
    }

    fun buildDebugBundle(runId: String, settingsSnapshot: Map<String, String> = emptyMap()): String {
        val entries = readTrace(runId)
        val safeSettings = settingsSnapshot.filterKeys { key ->
            val low = key.lowercase()
            !low.contains("key") && !low.contains("token") && !low.contains("secret") && !low.contains("password") && !low.startsWith("enc_")
        }.mapValues { (_, v) -> HookEngine.redactSecrets(v) }
        return buildString {
            appendLine("=== AI Company Debug Bundle ===")
            appendLine("runId: $runId")
            appendLine("steps: ${entries.size}")
            appendLine("totalInTokens: ${entries.sumOf { it.usage.inTokens }}")
            appendLine("totalOutTokens: ${entries.sumOf { it.usage.outTokens }}")
            appendLine("cacheReadTokens: ${entries.sumOf { it.usage.cacheReadTokens }}")
            appendLine("totalCostUsd: ${"%.5f".format(entries.sumOf { it.usage.costUsd })}")
            if (safeSettings.isNotEmpty()) {
                appendLine("--- settings (sanitized) ---")
                safeSettings.toSortedMap().forEach { (k, v) -> appendLine("$k=$v") }
            }
            appendLine("--- trace ---")
            entries.forEach { appendLine(json.encodeToString(it)) }
        }
    }

    private fun sanitizeEntry(dir: File, entry: TraceStepEntry): TraceStepEntry {
        val safeText = entry.text?.let { raw ->
            val redacted = HookEngine.redactSecrets(raw)
            if (redacted.length > OFFLOAD_LIMIT_CHARS) {
                val off = writeOffload(dir, "step_${entry.step}_text", redacted)
                redacted.take(1_200) + "\n...[truncated, saved to $off]"
            } else {
                redacted
            }
        }
        val safeCalls = entry.toolCalls.map {
            it.copy(argsSummary = HookEngine.redactSecrets(it.argsSummary).take(600))
        }
        val safeResults = entry.toolResults.map { res ->
            val redacted = HookEngine.redactSecrets(res.preview)
            if (redacted.length > OFFLOAD_LIMIT_CHARS && res.offloadedPath == null) {
                val off = writeOffload(dir, "step_${entry.step}_${res.name}", redacted)
                res.copy(preview = redacted.take(1_200) + "\n...[offloaded]", offloadedPath = off)
            } else {
                res.copy(preview = redacted.take(OFFLOAD_LIMIT_CHARS))
            }
        }
        val safeVerdicts = entry.hookVerdicts.map { HookEngine.redactSecrets(it).take(500) }
        return entry.copy(
            text = safeText,
            toolCalls = safeCalls,
            toolResults = safeResults,
            hookVerdicts = safeVerdicts
        )
    }

    private fun writeOffload(dir: File, prefix: String, content: String): String {
        val safePrefix = prefix.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(50)
        val file = File(dir, "offload_${safePrefix}_${UUID.randomUUID().toString().take(6)}.txt")
        runCatching { file.writeText(content) }
        return file.name
    }

    companion object {
        const val OFFLOAD_LIMIT_CHARS = 4_000
        const val MAX_KEPT_RUNS = 50
    }
}
