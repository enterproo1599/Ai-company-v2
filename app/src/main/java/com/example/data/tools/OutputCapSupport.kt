package com.example.data.tools

import java.io.File
import java.util.UUID

/**
 * Caps tool outputs at 30,000 chars using head + tail retention while writing the full payload
 * to tool-output/<id>.txt inside the workspace so agents can inspect slices on demand.
 */
object OutputCapSupport {
    const val MAX_TOOL_OUTPUT_CHARS = 30_000
    private const val HEAD_CHARS = 18_000
    private const val TAIL_CHARS = 9_000

    fun capWithOffload(
        content: String,
        workspaceRoot: File?,
        projectId: String?,
        toolName: String,
        maxChars: Int = MAX_TOOL_OUTPUT_CHARS
    ): String {
        if (content.length <= maxChars) return content
        val savedPath = workspaceRoot?.let { root ->
            runCatching {
                val dir = if (!projectId.isNullOrBlank()) File(root, "projects/$projectId/tool-output") else File(root, "tool-output")
                dir.mkdirs()
                val safe = toolName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
                val file = File(dir, "${safe}_${UUID.randomUUID().toString().take(8)}.txt")
                file.writeText(content)
                file.relativeTo(root).path
            }.getOrNull()
        }
        val head = content.take(HEAD_CHARS.coerceAtMost(maxChars / 2))
        val tail = content.takeLast(TAIL_CHARS.coerceAtMost(maxChars / 3))
        return buildString {
            appendLine("[OUTPUT TRUNCATED: ${content.length} chars total (limit $maxChars). Full output saved to: ${savedPath ?: "unavailable"}]")
            appendLine(head)
            appendLine("\n... [${content.length - head.length - tail.length} chars omitted] ...\n")
            append(tail)
        }.trim()
    }
}
