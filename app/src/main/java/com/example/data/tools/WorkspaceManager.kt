package com.example.data.tools

import com.example.data.room.AppDatabase
import com.example.data.room.entity.FileRecordEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/**
 * Validates generated or written files before committing them as project deliverables.
 * Phase 4B uses non-empty check; Phase 5A injects full structural validators (PDF/DOCX/XLSX/PNG/ZIP/CSV).
 */
interface WorkspaceFileValidator {
    suspend fun validate(path: String, mime: String, file: File): Result<Unit>
}

class BasicNonEmptyFileValidator : WorkspaceFileValidator {
    override suspend fun validate(path: String, mime: String, file: File): Result<Unit> = runCatching {
        require(file.exists() && file.length() > 0L) {
            "Generated file '$path' is empty or missing."
        }
    }
}

/**
 * Manages versioned project workspaces (`v1`, `v2`, ...) inside an isolated app directory,
 * enforcing path traversal protection and recording every file version in Room `file_records`.
 */
class WorkspaceManager(
    private val rootDir: File,
    private val database: AppDatabase,
    private var fileValidator: WorkspaceFileValidator = BasicNonEmptyFileValidator()
) {
    fun setValidator(validator: WorkspaceFileValidator) {
        fileValidator = validator
    }

    fun getWorkspaceRootDir(): File {
        if (!rootDir.exists()) rootDir.mkdirs()
        return rootDir
    }

    fun getProjectRoot(projectId: String): File {
        val safeProj = sanitizeSegment(projectId)
        val dir = File(rootDir, safeProj)
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun normalizeRelativePath(rawPath: String): String {
        val cleaned = rawPath.trim()
            .replace('\\', '/')
            .trimStart('/')
        require(cleaned.isNotEmpty()) { "File path cannot be empty." }
        val segments = cleaned.split('/').filter { it.isNotEmpty() }
        require(segments.isNotEmpty()) { "Invalid file path '$rawPath'." }
        for (seg in segments) {
            require(seg != "." && seg != "..") {
                "Path traversal detected in '$rawPath'. Writes/reads are confined to the project workspace."
            }
            require(!seg.contains(':')) { "Illegal character in path '$rawPath'." }
        }
        return segments.joinToString("/")
    }

    fun resolvePhysicalFile(projectId: String, relativePath: String, version: Int? = null): File {
        val normalized = normalizeRelativePath(relativePath)
        val projectRoot = getProjectRoot(projectId).canonicalFile
        val subRoot = if (version != null) {
            File(projectRoot, "v$version")
        } else {
            File(projectRoot, "latest")
        }
        val target = File(subRoot, normalized).canonicalFile
        val rootPath = projectRoot.path + File.separator
        require(target.path.startsWith(rootPath)) {
            "Resolved path '${target.path}' escapes workspace '$rootPath'."
        }
        return target
    }

    suspend fun writeFile(
        projectId: String,
        taskId: String?,
        relativePath: String,
        mime: String,
        bytes: ByteArray,
        createdBy: String,
        validateOutput: Boolean = true
    ): Result<FileRecordEntity> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeRelativePath(relativePath)
            val existing = database.storageDao().observeFileRecords(projectId).first()
                .filter { it.path == normalized }
            val nextVersion = (existing.maxOfOrNull { it.version } ?: 0) + 1

            val versionedFile = resolvePhysicalFile(projectId, normalized, version = nextVersion)
            versionedFile.parentFile?.mkdirs()
            versionedFile.writeBytes(bytes)

            if (validateOutput) {
                val validation = fileValidator.validate(normalized, mime, versionedFile)
                if (validation.isFailure) {
                    versionedFile.delete()
                    validation.getOrThrow()
                }
            }

            val latestFile = resolvePhysicalFile(projectId, normalized, version = null)
            latestFile.parentFile?.mkdirs()
            latestFile.writeBytes(bytes)

            val record = FileRecordEntity(
                id = "file_${UUID.randomUUID().toString().take(10)}",
                projectId = projectId,
                taskId = taskId,
                path = normalized,
                mime = mime,
                version = nextVersion,
                createdBy = createdBy,
                createdAt = System.currentTimeMillis()
            )
            database.storageDao().insertFileRecord(record)
            record
        }
    }

    suspend fun readFileBytes(
        projectId: String,
        relativePath: String,
        version: Int? = null
    ): Result<ByteArray> = withContext(Dispatchers.IO) {
        runCatching {
            val normalized = normalizeRelativePath(relativePath)
            val file = resolvePhysicalFile(projectId, normalized, version)
            if (file.exists()) {
                file.readBytes()
            } else if (version == null) {
                val records = database.storageDao().observeFileRecords(projectId).first()
                    .filter { it.path == normalized }
                val latestVer = records.maxOfOrNull { it.version }
                    ?: throw IllegalArgumentException("File '$normalized' not found in project workspace.")
                val vFile = resolvePhysicalFile(projectId, normalized, version = latestVer)
                require(vFile.exists()) { "Versioned file '$normalized' (v$latestVer) missing on disk." }
                vFile.readBytes()
            } else {
                throw IllegalArgumentException("Version v$version of '$normalized' not found.")
            }
        }
    }

    suspend fun readFileText(
        projectId: String,
        relativePath: String,
        version: Int? = null
    ): Result<String> = readFileBytes(projectId, relativePath, version).map { it.decodeToString() }

    fun getWorkspaceFile(projectId: String, relativePath: String, version: Int? = null): Result<File> = runCatching {
        val normalized = normalizeRelativePath(relativePath)
        val file = resolvePhysicalFile(projectId, normalized, version)
        if (file.exists()) {
            file
        } else if (version == null) {
            val records = kotlinx.coroutines.runBlocking { database.storageDao().observeFileRecords(projectId).first() }
                .filter { it.path == normalized }
            val latestVer = records.maxOfOrNull { it.version }
                ?: throw IllegalArgumentException("File '$normalized' not found in workspace.")
            val vFile = resolvePhysicalFile(projectId, normalized, latestVer)
            require(vFile.exists()) { "File '$normalized' (v$latestVer) missing on disk." }
            vFile
        } else {
            throw IllegalArgumentException("Version v$version of '$normalized' not found.")
        }
    }

    suspend fun listFiles(projectId: String): List<FileRecordEntity> =
        database.storageDao().observeFileRecords(projectId).first()

    private fun sanitizeSegment(raw: String): String {
        val cleaned = raw.replace(Regex("[^A-Za-z0-9_.-]"), "_")
        require(cleaned.isNotBlank() && cleaned != "." && cleaned != "..") {
            "Invalid project identifier '$raw'."
        }
        return cleaned
    }
}
