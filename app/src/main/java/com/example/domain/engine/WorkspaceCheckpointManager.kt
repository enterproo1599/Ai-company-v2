package com.example.domain.engine

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.util.UUID

@Serializable
data class WorkspaceCheckpointInfo(
    val id: String,
    val projectId: String,
    val label: String,
    val method: String, // "git" or "snapshot"
    val createdAt: Long,
    val touchedFiles: List<String> = emptyList()
)

data class WorkspaceDiffResult(
    val checkpointId: String,
    val method: String,
    val summary: String,
    val unifiedDiff: String
)

/**
 * Provides git-backed checkpoints (auto-commit when git exists) with deterministic `.checkpoints/`
 * copy-on-write snapshot fallback when git is absent, plus diff & rewind support (Phase E6).
 */
class WorkspaceCheckpointManager(
    private val workspaceRoot: File
) {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    private fun projectDir(projectId: String): File =
        File(workspaceRoot, "projects/${projectId.replace(Regex("[^A-Za-z0-9_.-]"), "_")}").apply { mkdirs() }

    private fun checkpointsRoot(projDir: File): File =
        File(projDir, ".checkpoints").apply { mkdirs() }

    suspend fun createCheckpoint(
        projectId: String,
        label: String,
        backend: ExecutionBackend? = null,
        runtimeFacts: RuntimeFacts? = null
    ): Result<WorkspaceCheckpointInfo> = runCatching {
        val projDir = projectDir(projectId)
        val useGit = backend != null && !runtimeFacts?.gitVersion.isNullOrBlank()
        if (useGit) {
            val gitRes = createGitCheckpoint(projectId, projDir, label, backend!!)
            if (gitRes.isSuccess) return@runCatching gitRes.getOrThrow()
        }
        createSnapshotCheckpoint(projectId, projDir, label)
    }

    private suspend fun createGitCheckpoint(
        projectId: String,
        projDir: File,
        label: String,
        backend: ExecutionBackend
    ): Result<WorkspaceCheckpointInfo> = runCatching {
        val gitDir = File(projDir, ".git")
        if (!gitDir.exists()) {
            val init = backend.exec(
                "git init && git config user.name 'AI Company Agent' && git config user.email 'agent@aicompany.local' && echo '.checkpoints/' >> .gitignore && echo '.runs/' >> .gitignore",
                cwd = projDir,
                timeoutS = 20
            )
            require(init.exitCode == 0) { "git init failed: ${init.stderr}" }
        }
        val safeMsg = label.replace("'", "").take(120).ifBlank { "checkpoint" }
        val commitCmd = "git add -A && (git diff --cached --quiet || git commit -m '$safeMsg') && git rev-parse HEAD"
        val res = backend.exec(commitCmd, cwd = projDir, timeoutS = 20)
        require(res.exitCode == 0) { "git commit failed: ${res.stderr}" }
        val commitHash = res.stdout.trim().lines().lastOrNull { it.isNotBlank() }?.trim()
            ?: error("Missing commit hash from git rev-parse HEAD")
        val info = WorkspaceCheckpointInfo(
            id = commitHash.take(12),
            projectId = projectId,
            label = safeMsg,
            method = "git",
            createdAt = System.currentTimeMillis()
        )
        saveCheckpointMeta(projDir, info)
        info
    }

    private fun createSnapshotCheckpoint(
        projectId: String,
        projDir: File,
        label: String
    ): WorkspaceCheckpointInfo {
        val cpId = "snap_${System.currentTimeMillis()}_${UUID.randomUUID().toString().take(6)}"
        val cpDir = File(checkpointsRoot(projDir), cpId).apply { mkdirs() }
        val filesDir = File(cpDir, "files").apply { mkdirs() }
        val touched = mutableListOf<String>()

        projDir.walkTopDown()
            .onEnter { dir -> dir.name !in setOf(".checkpoints", ".runs", ".git", ".code_runs") }
            .filter { it.isFile && it.length() <= 5 * 1024 * 1024L }
            .forEach { file ->
                val rel = file.relativeTo(projDir).path.replace('\\', '/')
                val dest = File(filesDir, rel)
                dest.parentFile?.mkdirs()
                file.copyTo(dest, overwrite = true)
                touched.add(rel)
            }

        val info = WorkspaceCheckpointInfo(
            id = cpId,
            projectId = projectId,
            label = label.take(120).ifBlank { "snapshot" },
            method = "snapshot",
            createdAt = System.currentTimeMillis(),
            touchedFiles = touched.sorted()
        )
        saveCheckpointMeta(projDir, info)
        return info
    }

    private fun saveCheckpointMeta(projDir: File, info: WorkspaceCheckpointInfo) {
        val metaDir = File(checkpointsRoot(projDir), "_meta").apply { mkdirs() }
        File(metaDir, "${info.createdAt}_${info.id}.json").writeText(json.encodeToString(info))
    }

    fun listCheckpoints(projectId: String): List<WorkspaceCheckpointInfo> {
        val projDir = projectDir(projectId)
        val metaDir = File(checkpointsRoot(projDir), "_meta")
        if (!metaDir.exists()) return emptyList()
        return metaDir.listFiles()
            .orEmpty()
            .filter { it.extension == "json" }
            .mapNotNull { runCatching { json.decodeFromString<WorkspaceCheckpointInfo>(it.readText()) }.getOrNull() }
            .sortedByDescending { it.createdAt }
    }

    suspend fun diffSinceCheckpoint(
        projectId: String,
        checkpointId: String,
        backend: ExecutionBackend? = null
    ): Result<WorkspaceDiffResult> = runCatching {
        val projDir = projectDir(projectId)
        val meta = listCheckpoints(projectId).firstOrNull { it.id == checkpointId }
        if (meta?.method == "git" && backend != null && File(projDir, ".git").exists()) {
            val safeId = checkpointId.replace(Regex("[^A-Za-z0-9_.-]"), "")
            val stat = backend.exec("git diff --stat $safeId", cwd = projDir, timeoutS = 15)
            val patch = backend.exec("git diff $safeId", cwd = projDir, timeoutS = 15)
            require(patch.exitCode == 0) { "git diff failed: ${patch.stderr}" }
            return@runCatching WorkspaceDiffResult(
                checkpointId = checkpointId,
                method = "git",
                summary = stat.stdout.trim().ifBlank { "No changes since $checkpointId" },
                unifiedDiff = patch.stdout.trim()
            )
        }
        val filesDir = File(checkpointsRoot(projDir), "$checkpointId/files")
        require(filesDir.exists()) { "Checkpoint '$checkpointId' not found." }
        val diffLines = mutableListOf<String>()
        val snapFiles = filesDir.walkTopDown().filter { it.isFile }
            .associateBy { it.relativeTo(filesDir).path.replace('\\', '/') }
        val currentFiles = projDir.walkTopDown()
            .onEnter { dir -> dir.name !in setOf(".checkpoints", ".runs", ".git", ".code_runs") }
            .filter { it.isFile }
            .associateBy { it.relativeTo(projDir).path.replace('\\', '/') }
        val allPaths = (snapFiles.keys + currentFiles.keys).sorted()
        var changedCount = 0
        for (rel in allPaths) {
            val oldText = snapFiles[rel]?.let { runCatching { it.readText() }.getOrNull() }
            val newText = currentFiles[rel]?.let { runCatching { it.readText() }.getOrNull() }
            if (oldText == newText) continue
            changedCount++
            diffLines.add("--- a/$rel")
            diffLines.add("+++ b/$rel")
            val oldLines = oldText?.lines().orEmpty()
            val newLines = newText?.lines().orEmpty()
            oldLines.filter { it !in newLines }.take(20).forEach { diffLines.add("- $it") }
            newLines.filter { it !in oldLines }.take(20).forEach { diffLines.add("+ $it") }
        }
        WorkspaceDiffResult(
            checkpointId = checkpointId,
            method = "snapshot",
            summary = if (changedCount == 0) "No changes since $checkpointId" else "$changedCount file(s) changed since $checkpointId",
            unifiedDiff = diffLines.joinToString("\n")
        )
    }

    suspend fun rewind(
        projectId: String,
        checkpointId: String,
        backend: ExecutionBackend? = null
    ): Result<String> = runCatching {
        val projDir = projectDir(projectId)
        val meta = listCheckpoints(projectId).firstOrNull { it.id == checkpointId }
        if (meta?.method == "git" && backend != null && File(projDir, ".git").exists()) {
            val safeId = checkpointId.replace(Regex("[^A-Za-z0-9_.-]"), "")
            val res = backend.exec("git reset --hard $safeId && git clean -fd -e .checkpoints -e .runs", cwd = projDir, timeoutS = 20)
            require(res.exitCode == 0) { "git reset failed: ${res.stderr}" }
            return@runCatching "Rewound git workspace to checkpoint $safeId."
        }
        val filesDir = File(checkpointsRoot(projDir), "$checkpointId/files")
        require(filesDir.exists()) { "Snapshot checkpoint '$checkpointId' not found." }
        val snapMap = filesDir.walkTopDown().filter { it.isFile }
            .associateBy { it.relativeTo(filesDir).path.replace('\\', '/') }

        // Remove files added after snapshot
        projDir.walkTopDown()
            .onEnter { dir -> dir.name !in setOf(".checkpoints", ".runs", ".git", ".code_runs") }
            .filter { it.isFile }
            .forEach { current ->
                val rel = current.relativeTo(projDir).path.replace('\\', '/')
                if (rel !in snapMap) current.delete()
            }
        // Restore snapshotted files
        snapMap.forEach { (rel, src) ->
            val dest = File(projDir, rel)
            dest.parentFile?.mkdirs()
            src.copyTo(dest, overwrite = true)
        }
        "Rewound workspace to snapshot '$checkpointId' (${snapMap.size} file(s) restored)."
    }
}
