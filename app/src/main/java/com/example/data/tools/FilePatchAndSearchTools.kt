package com.example.data.tools

import com.example.domain.engine.ToolExecutionOutcome
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File

/**
 * Full Claude Code / Hermes parity file editing & search tools:
 * - file.read (with offset/limit line slicing)
 * - file.write (with append support)
 * - file.edit (exact unique match replace)
 * - file.multi_edit (atomic multi-replace)
 * - file.glob (glob pattern matching)
 * - file.grep (regex search with context lines)
 */
class FilePatchAndSearchTools(
    private val workspaceRoot: File
) {
    private fun resolveSafe(projectId: String, rawPath: String): File? {
        val clean = rawPath.trim().replace('\\', '/').removePrefix("/")
        if (clean.isEmpty() || clean.contains("..")) return null
        val projectBase = File(workspaceRoot, "projects/$projectId").apply { mkdirs() }
        val candidate = File(projectBase, clean)
        if (!candidate.canonicalPath.startsWith(projectBase.canonicalPath)) return null
        return candidate
    }

    fun readWithRange(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val path = (args["path"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("file.read", "Missing required 'path'.", false)
        val file = resolveSafe(projectId, path) ?: return ToolExecutionOutcome("file.read", "Invalid or out-of-workspace path '$path'.", false)
        if (!file.exists() || !file.isFile) {
            return ToolExecutionOutcome("file.read", "File not found: $path", false)
        }
        val lines = file.readLines()
        val offset = ((args["offset"] as? JsonPrimitive)?.intOrNull ?: 1).coerceAtLeast(1)
        val limit = ((args["limit"] as? JsonPrimitive)?.intOrNull ?: 400).coerceIn(1, 2000)
        val slice = lines.drop(offset - 1).take(limit)
        val numbered = slice.mapIndexed { idx, line -> "${offset + idx}: $line" }.joinToString("\n")
        val body = "File: $path (lines $offset..${(offset - 1 + slice.size).coerceAtLeast(offset - 1)} of ${lines.size})\n$numbered"
        return ToolExecutionOutcome("file.read", OutputCapSupport.capWithOffload(body, workspaceRoot, projectId, "file.read"), true)
    }

    fun writeOrAppend(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val path = (args["path"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("file.write", "Missing required 'path'.", false)
        val content = (args["content"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("file.write", "Missing required 'content'.", false)
        val append = (args["append"] as? JsonPrimitive)?.content?.equals("true", ignoreCase = true) == true
        val file = resolveSafe(projectId, path) ?: return ToolExecutionOutcome("file.write", "Invalid or out-of-workspace path '$path'.", false)
        file.parentFile?.mkdirs()
        if (append && file.exists()) {
            file.appendText(content)
        } else {
            file.writeText(content)
        }
        return ToolExecutionOutcome(
            source = "file.write",
            content = "${if (append) "Appended" else "Wrote"} ${content.length} chars to $path (total ${file.length()} bytes).",
            success = true
        )
    }

    fun editExactUnique(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val path = (args["path"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("file.edit", "Missing 'path'.", false)
        val oldStr = (args["old_string"] as? JsonPrimitive)?.content ?: (args["old"] as? JsonPrimitive)?.content
            ?: return ToolExecutionOutcome("file.edit", "Missing 'old_string'.", false)
        val newStr = (args["new_string"] as? JsonPrimitive)?.content ?: (args["new"] as? JsonPrimitive)?.content
            ?: return ToolExecutionOutcome("file.edit", "Missing 'new_string'.", false)
        val file = resolveSafe(projectId, path) ?: return ToolExecutionOutcome("file.edit", "Invalid path '$path'.", false)
        if (!file.exists()) return ToolExecutionOutcome("file.edit", "File not found: $path", false)
        val current = file.readText()
        val occurrences = current.windowed(oldStr.length, 1).count { it == oldStr }
        if (occurrences == 0) return ToolExecutionOutcome("file.edit", "old_string not found in $path.", false)
        if (occurrences > 1) return ToolExecutionOutcome("file.edit", "old_string matched $occurrences times in $path; provide a more unique snippet.", false)
        file.writeText(current.replaceFirst(oldStr, newStr))
        return ToolExecutionOutcome("file.edit", "Replaced unique match in $path (${file.length()} bytes).", true)
    }

    fun multiEdit(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val path = (args["path"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("file.multi_edit", "Missing 'path'.", false)
        val edits = args["edits"] as? JsonArray ?: return ToolExecutionOutcome("file.multi_edit", "Missing 'edits' array.", false)
        val file = resolveSafe(projectId, path) ?: return ToolExecutionOutcome("file.multi_edit", "Invalid path '$path'.", false)
        if (!file.exists()) return ToolExecutionOutcome("file.multi_edit", "File not found: $path", false)
        var text = file.readText()
        edits.forEachIndexed { idx, el ->
            val obj = el as? JsonObject ?: return ToolExecutionOutcome("file.multi_edit", "Edit #$idx must be an object.", false)
            val oldStr = (obj["old_string"] as? JsonPrimitive)?.content ?: (obj["old"] as? JsonPrimitive)?.content
                ?: return ToolExecutionOutcome("file.multi_edit", "Edit #$idx missing 'old_string'.", false)
            val newStr = (obj["new_string"] as? JsonPrimitive)?.content ?: (obj["new"] as? JsonPrimitive)?.content
                ?: return ToolExecutionOutcome("file.multi_edit", "Edit #$idx missing 'new_string'.", false)
            val count = text.windowed(oldStr.length, 1).count { it == oldStr }
            if (count != 1) {
                return ToolExecutionOutcome("file.multi_edit", "Atomic abort: edit #$idx matched $count times (expected exactly 1).", false)
            }
            text = text.replaceFirst(oldStr, newStr)
        }
        file.writeText(text)
        return ToolExecutionOutcome("file.multi_edit", "Applied ${edits.size} atomic edits to $path.", true)
    }

    fun glob(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val pattern = (args["pattern"] as? JsonPrimitive)?.content?.trim().orEmpty().ifEmpty { "*" }
        val base = File(workspaceRoot, "projects/$projectId").apply { mkdirs() }
        val regex = globToRegex(pattern)
        val matches = base.walkTopDown()
            .filter { it.isFile }
            .map { it.relativeTo(base).path.replace('\\', '/') }
            .filter { regex.matches(it) }
            .take(500)
            .toList()
        val body = if (matches.isEmpty()) "No files matched pattern '$pattern'." else matches.joinToString("\n")
        return ToolExecutionOutcome("file.glob", OutputCapSupport.capWithOffload(body, workspaceRoot, projectId, "file.glob"), true)
    }

    fun grep(projectId: String, args: JsonObject): ToolExecutionOutcome {
        val pattern = (args["pattern"] as? JsonPrimitive)?.content ?: return ToolExecutionOutcome("file.grep", "Missing 'pattern'.", false)
        val contextLines = ((args["context"] as? JsonPrimitive)?.intOrNull ?: 1).coerceIn(0, 5)
        val regex = runCatching { Regex(pattern, RegexOption.IGNORE_CASE) }.getOrElse {
            return ToolExecutionOutcome("file.grep", "Invalid regex '$pattern': ${it.message}", false)
        }
        val base = File(workspaceRoot, "projects/$projectId").apply { mkdirs() }
        val hits = mutableListOf<String>()
        for (file in base.walkTopDown().filter { it.isFile && it.length() < 2_000_000L }) {
            val rel = file.relativeTo(base).path.replace('\\', '/')
            val lines = runCatching { file.readLines() }.getOrNull() ?: continue
            lines.forEachIndexed { idx, line ->
                if (regex.containsMatchIn(line) && hits.size < 200) {
                    val start = (idx - contextLines).coerceAtLeast(0)
                    val end = (idx + contextLines).coerceAtMost(lines.lastIndex)
                    hits.add("$rel:${idx + 1}\n" + (start..end).joinToString("\n") { "  ${it + 1}: ${lines[it]}" })
                }
            }
        }
        val body = if (hits.isEmpty()) "No matches for /$pattern/." else hits.joinToString("\n---\n")
        return ToolExecutionOutcome("file.grep", OutputCapSupport.capWithOffload(body, workspaceRoot, projectId, "file.grep"), true)
    }

    private fun globToRegex(glob: String): Regex {
        val sb = StringBuilder("^")
        var i = 0
        while (i < glob.length) {
            val c = glob[i]
            when (c) {
                '*' -> {
                    if (i + 1 < glob.length && glob[i + 1] == '*') {
                        sb.append(".*")
                        i++
                    } else {
                        sb.append("[^/]*")
                    }
                }
                '?' -> sb.append("[^/]")
                '.', '(', ')', '+', '|', '^', '$', '[', ']', '{', '}', '\\' -> sb.append('\\').append(c)
                else -> sb.append(c)
            }
            i++
        }
        sb.append("$")
        return Regex(sb.toString())
    }
}
