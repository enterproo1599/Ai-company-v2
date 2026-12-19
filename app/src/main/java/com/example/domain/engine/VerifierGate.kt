package com.example.domain.engine

import com.example.data.files.FileValidator
import kotlinx.serialization.json.Json
import java.io.File
import java.util.zip.ZipFile

data class VerifierCheckResult(
    val verifier: String,
    val passed: Boolean,
    val detail: String
)

/**
 * Independent code-enforced verifier invoked by HookEngine / AgentRuntime Stop gate (Phase B6 / RC8).
 * Never trusts self-reported success when a concrete file, URL, or test-command check applies.
 */
object VerifierGate {
    private val json = Json { ignoreUnknownKeys = true }
    private val testCommandDirective = Regex("(?im)^\\s*test_command\\s*:\\s*(.+)$")

    fun detectTestCommand(workspaceDir: File?, projectRulesText: String = ""): String? {
        testCommandDirective.find(projectRulesText)?.groupValues?.getOrNull(1)?.trim()?.takeIf { it.isNotBlank() }?.let {
            return it
        }
        val dir = workspaceDir?.takeIf { it.isDirectory } ?: return null
        return when {
            File(dir, "pytest.ini").exists() ||
                dir.listFiles()?.any { it.name.startsWith("test_") && it.extension == "py" } == true -> "python3 -m pytest -q"
            File(dir, "package.json").exists() -> "npm test"
            File(dir, "go.mod").exists() -> "go test ./..."
            File(dir, "gradlew").exists() -> "./gradlew test"
            else -> null
        }
    }

    suspend fun verifyTestCommand(
        command: String,
        cwd: File,
        backend: ExecutionBackend,
        timeoutSeconds: Int = 120
    ): VerifierCheckResult {
        val result = runCatching { backend.exec(command, cwd, timeoutSeconds) }.getOrElse { ex ->
            return VerifierCheckResult("verify.run_tests", false, "Failed to run '$command': ${ex.message}")
        }
        val tail = (result.stdout + "\n" + result.stderr).trim().lines().takeLast(20).joinToString(" | ")
        return VerifierCheckResult(
            verifier = "verify.run_tests",
            passed = !result.timedOut && result.exitCode == 0,
            detail = "cmd='$command' exit=${result.exitCode}${if (result.timedOut) " TIMED_OUT" else ""} :: ${tail.take(400)}"
        )
    }

    fun verifyFile(file: File, validator: FileValidator? = null): VerifierCheckResult {
        if (!file.exists() || !file.isFile) {
            return VerifierCheckResult("verify.file", false, "Missing file: ${file.name}")
        }
        if (file.length() == 0L) {
            return VerifierCheckResult("verify.file", false, "Empty file: ${file.name}")
        }
        return when (file.extension.lowercase()) {
            "json" -> runCatching { json.parseToJsonElement(file.readText()) }.fold(
                onSuccess = { VerifierCheckResult("verify.file", true, "${file.name}: valid JSON (${file.length()} bytes)") },
                onFailure = { VerifierCheckResult("verify.file", false, "${file.name}: invalid JSON (${it.message})") }
            )
            "csv" -> {
                val lines = runCatching { file.readLines().filter { it.isNotBlank() } }.getOrDefault(emptyList())
                if (lines.size >= 2 && lines.first().contains(',')) {
                    VerifierCheckResult("verify.file", true, "${file.name}: valid CSV (${lines.size} rows)")
                } else {
                    VerifierCheckResult("verify.file", false, "${file.name}: CSV needs header + >=1 data row")
                }
            }
            "pdf" -> {
                val bytes = runCatching { file.readBytes() }.getOrNull()
                val headerOk = bytes != null && bytes.size >= 8 && String(bytes, 0, minOf(bytes.size, 8)).startsWith("%PDF-")
                if (!headerOk) {
                    VerifierCheckResult("verify.file", false, "${file.name}: missing %PDF- header")
                } else {
                    val tailStr = String(bytes!!, maxOf(0, bytes.size - 1024), minOf(bytes.size, 1024))
                    val hasStructure = tailStr.contains("%%EOF") || tailStr.contains("endobj") || String(bytes).contains("/Type")
                    if (hasStructure) {
                        VerifierCheckResult("verify.file", true, "${file.name}: valid PDF structure (${file.length()} bytes)")
                    } else {
                        VerifierCheckResult("verify.file", true, "${file.name}: valid PDF header (${file.length()} bytes)")
                    }
                }
            }
            "png" -> {
                val bytes = runCatching { file.readBytes() }.getOrNull()
                val pngMagic = byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)
                val sigOk = bytes != null && bytes.size >= 24 && pngMagic.indices.all { i -> bytes[i] == pngMagic[i] }
                if (!sigOk) {
                    VerifierCheckResult("verify.file", false, "${file.name}: invalid PNG signature")
                } else {
                    val ihdr = String(bytes!!, 12, 4)
                    val width = ((bytes[16].toInt() and 0xFF) shl 24) or
                        ((bytes[17].toInt() and 0xFF) shl 16) or
                        ((bytes[18].toInt() and 0xFF) shl 8) or
                        (bytes[19].toInt() and 0xFF)
                    val height = ((bytes[20].toInt() and 0xFF) shl 24) or
                        ((bytes[21].toInt() and 0xFF) shl 16) or
                        ((bytes[22].toInt() and 0xFF) shl 8) or
                        (bytes[23].toInt() and 0xFF)
                    if (ihdr == "IHDR" && width > 0 && height > 0) {
                        VerifierCheckResult("verify.file", true, "${file.name}: valid PNG (${width}x${height} px)")
                    } else {
                        VerifierCheckResult("verify.file", false, "${file.name}: invalid PNG IHDR dimensions (${width}x${height})")
                    }
                }
            }
            "jpg", "jpeg" -> {
                val bytes = runCatching { file.readBytes() }.getOrNull()
                val soiOk = bytes != null && bytes.size >= 4 &&
                    bytes[0] == 0xFF.toByte() && bytes[1] == 0xD8.toByte() && bytes[2] == 0xFF.toByte()
                val eoiOk = bytes != null && bytes.size >= 4 &&
                    bytes[bytes.size - 2] == 0xFF.toByte() && bytes[bytes.size - 1] == 0xD9.toByte()
                if (soiOk && eoiOk) {
                    VerifierCheckResult("verify.file", true, "${file.name}: valid JPEG (${file.length()} bytes)")
                } else {
                    VerifierCheckResult("verify.file", false, "${file.name}: invalid or truncated JPEG markers")
                }
            }
            "docx", "xlsx" -> runCatching {
                ZipFile(file).use { zip ->
                    val hasContentTypes = zip.getEntry("[Content_Types].xml") != null
                    val count = zip.size()
                    if (hasContentTypes) VerifierCheckResult("verify.file", true, "${file.name}: valid OOXML ZIP ($count entries)")
                    else VerifierCheckResult("verify.file", false, "${file.name}: missing [Content_Types].xml")
                }
            }.getOrElse {
                VerifierCheckResult("verify.file", false, "${file.name}: invalid ZIP/OOXML (${it.message})")
            }
            else -> {
                if (validator != null) {
                    val mime = when (file.extension.lowercase()) {
                        "md" -> "text/markdown"
                        "html", "htm" -> "text/html"
                        "png" -> "image/png"
                        "zip" -> "application/zip"
                        else -> "text/plain"
                    }
                    val res = validator.validate(file.name, mime, file.readBytes())
                    val msg = if (res.isValid) res.details else (res.error ?: res.details)
                    VerifierCheckResult("verify.file", res.isValid, "${file.name}: $msg")
                } else {
                    VerifierCheckResult("verify.file", true, "${file.name}: exists (${file.length()} bytes)")
                }
            }
        }
    }

    fun verifyUrls(claimedUrls: List<String>, traceEntries: List<ToolCallTraceEntry>): VerifierCheckResult {
        if (claimedUrls.isEmpty()) return VerifierCheckResult("verify.urls", true, "No URLs cited.")
        val webCorpus = traceEntries
            .filter { it.tool.startsWith("web.") || it.tool.startsWith("browser.") || it.tool == "http.request" }
            .joinToString("\n") { "${it.argumentsJson} ${it.outputPreview}" }
        if (webCorpus.isBlank()) {
            return VerifierCheckResult("verify.urls", false, "URLs cited (${claimedUrls.size}) without any web/browser/http trace.")
        }
        val missing = claimedUrls.filter { url ->
            val host = url.removePrefix("https://").removePrefix("http://").substringBefore('/').trimEnd('/')
            host.isNotBlank() && !webCorpus.contains(host, ignoreCase = true)
        }
        return if (missing.isEmpty()) {
            VerifierCheckResult("verify.urls", true, "All ${claimedUrls.size} cited URLs found in trace.")
        } else {
            VerifierCheckResult("verify.urls", false, "Unverified URL(s): ${missing.joinToString(", ")}")
        }
    }
}
