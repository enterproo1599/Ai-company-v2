package com.example.domain.engine

import com.example.domain.models.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

data class RepairedToolArgs(
    val argumentsJson: String,
    val wasRepaired: Boolean,
    val repairsApplied: List<String> = emptyList()
)

/**
 * Deterministic JSON & schema repair for tool calls (Phase B4) across weak/open BYOK models.
 * Handles trailing commas, single quotes, unquoted keys, truncated braces, string-wrapped JSON,
 * scalar coercion, and common parameter aliases (`file_path|path|filename`, `cmd|command`).
 */
object ToolCallRepair {
    private val strictJson = Json { ignoreUnknownKeys = true; isLenient = false }
    private val lenientJson = Json { ignoreUnknownKeys = true; isLenient = true }
    private val trailingCommaRegex = Regex(",\\s*([}\\]])")
    private val unquotedKeyRegex = Regex("([\\{,]\\s*)([A-Za-z_][A-Za-z0-9_]*)\\s*:")
    private val singleQuotedPairRegex = Regex("'([^'\\\\]*(?:\\\\.[^'\\\\]*)*)'")

    fun repairJsonText(raw: String): Pair<String, List<String>> {
        var s = raw.trim()
        val applied = mutableListOf<String>()
        if (s.isEmpty()) return "{}" to listOf("empty_to_object")

        // Unwrap string-wrapped JSON object e.g. "\"{\\\"path\\\":\\\"a.txt\\\"}\""
        if (s.startsWith("\"") && s.endsWith("\"") && s.length >= 4) {
            val unwrapped = runCatching { lenientJson.parseToJsonElement(s).jsonPrimitive.contentOrNull }.getOrNull()
            if (unwrapped != null && unwrapped.trimStart().startsWith("{")) {
                s = unwrapped.trim()
                applied.add("unwrapped_string_json")
            }
        }

        // Convert single quotes to double quotes when strict JSON fails
        if (runCatching { strictJson.parseToJsonElement(s) }.isFailure && s.contains("'")) {
            val replaced = singleQuotedPairRegex.replace(s) { m ->
                val inner = m.groupValues[1].replace("\"", "\\\"")
                "\"$inner\""
            }
            if (replaced != s) {
                s = replaced
                applied.add("single_to_double_quotes")
            }
        }

        // Remove trailing commas
        val noTrailing = trailingCommaRegex.replace(s, "$1")
        if (noTrailing != s) {
            s = noTrailing
            applied.add("removed_trailing_comma")
        }

        // Quote bare object keys
        if (runCatching { strictJson.parseToJsonElement(s) }.isFailure) {
            val quotedKeys = unquotedKeyRegex.replace(s) { m -> "${m.groupValues[1]}\"${m.groupValues[2]}\":" }
            if (quotedKeys != s) {
                s = quotedKeys
                applied.add("quoted_bare_keys")
            }
        }

        // Close truncated braces/brackets
        if (runCatching { strictJson.parseToJsonElement(s) }.isFailure) {
            val closed = closeTruncatedJson(s)
            if (closed != s) {
                s = closed
                applied.add("closed_truncated_brackets")
            }
        }

        // Final trailing comma sweep after closing
        val finalClean = trailingCommaRegex.replace(s, "$1")
        return finalClean to applied
    }

    fun repairArguments(rawArgs: String, spec: ToolSpec? = null): RepairedToolArgs {
        val (repairedText, textFixes) = repairJsonText(rawArgs)
        val fixes = textFixes.toMutableList()
        val obj = runCatching { lenientJson.parseToJsonElement(repairedText) as? JsonObject }.getOrNull()
            ?: return RepairedToolArgs(rawArgs, wasRepaired = false, repairsApplied = emptyList())

        val props = spec?.let {
            runCatching { lenientJson.parseToJsonElement(it.jsonSchema).jsonObject["properties"]?.jsonObject }.getOrNull()
        }

        val mapped = linkedMapOf<String, JsonElement>()
        for ((k, v) in obj) {
            var targetKey = k
            if (props != null && k !in props) {
                val alias = resolveAlias(k, props.keys)
                if (alias != null) {
                    targetKey = alias
                    fixes.add("alias:$k->$alias")
                }
            }
            val expectedType = props?.get(targetKey)?.let { el ->
                (el as? JsonObject)?.get("type")?.let { t -> (t as? JsonPrimitive)?.contentOrNull }
            }
            val coerced = coerceValue(v, expectedType)
            if (coerced !== v) fixes.add("coerce:$targetKey->$expectedType")
            mapped[targetKey] = coerced
        }

        val resultJson = JsonObject(mapped).toString()
        val changed = fixes.isNotEmpty() || (resultJson != rawArgs.trim() && textFixes.isNotEmpty())
        return RepairedToolArgs(resultJson, wasRepaired = changed, repairsApplied = fixes)
    }

    fun formatUnknownToolError(unknownTool: String, availableTools: Collection<String>): String {
        val suggestions = availableTools
            .map { it to similarityScore(unknownTool.lowercase(), it.lowercase()) }
            .sortedByDescending { it.second }
            .take(3)
            .filter { it.second > 0.2 }
            .map { it.first }
        val suggestText = if (suggestions.isNotEmpty()) {
            "Did you mean: ${suggestions.joinToString(", ")}? (or call tool.search)"
        } else {
            "Call tool.search with a keyword to find available tools."
        }
        return "ERROR: unknown tool '$unknownTool'.\nHINT: $suggestText"
    }

    fun formatToolError(toolName: String, rawError: String, workspaceDir: File? = null): String {
        val clean = rawError.trim()
        if (clean.startsWith("ERROR:") && clean.contains("\nHINT:")) return clean
        val low = clean.lowercase()
        val hint = when {
            low.contains("not found") || low.contains("no such file") || low.contains("does not exist") -> {
                val listing = workspaceDir?.takeIf { it.isDirectory }
                    ?.listFiles()?.take(12)?.joinToString(", ") { it.name }.orEmpty()
                if (listing.isNotBlank()) "Check the path. Workspace contains: $listing"
                else "Use file.glob or workspace.list to inspect existing file paths before reading/editing."
            }
            low.contains("exit_code:") || low.contains("exit code") || low.contains("failed") -> {
                "Read the error output carefully (last 40 lines), fix the root cause, and rerun."
            }
            low.contains("unique") || low.contains("multiple match") -> {
                "Include more surrounding context lines in old_text so it matches exactly one location."
            }
            low.contains("timeout") -> {
                "Run a narrower command or use shell.start for long-running jobs."
            }
            else -> "Check the arguments against the tool schema and try a different approach."
        }
        val body = clean.lines().takeLast(40).joinToString("\n")
        return "ERROR: [$toolName] $body\nHINT: $hint"
    }

    private fun resolveAlias(rawKey: String, allowedKeys: Set<String>): String? {
        val low = rawKey.lowercase()
        val candidates = when (low) {
            "file_path", "filepath", "filename", "file", "target_file" -> listOf("path", "file_path")
            "cmd", "shell_cmd", "script" -> listOf("command", "cmd")
            "text", "body", "data" -> listOf("content", "new_text")
            "search", "q", "term" -> listOf("query", "pattern")
            "old", "find", "search_text" -> listOf("old_text")
            "new", "replace", "replacement" -> listOf("new_text")
            else -> emptyList()
        }
        return candidates.firstOrNull { it in allowedKeys }
    }

    private fun coerceValue(value: JsonElement, expectedType: String?): JsonElement {
        if (value !is JsonPrimitive || expectedType == null) return value
        return when (expectedType) {
            "integer" -> if (value.isString) value.content.trim().toIntOrNull()?.let { JsonPrimitive(it) } ?: value else value
            "number" -> if (value.isString) value.content.trim().toDoubleOrNull()?.let { JsonPrimitive(it) } ?: value else value
            "boolean" -> if (value.isString) when (value.content.trim().lowercase()) {
                "true", "1", "yes" -> JsonPrimitive(true)
                "false", "0", "no" -> JsonPrimitive(false)
                else -> value
            } else value
            "array" -> if (value.isString && value.content.trimStart().startsWith("[")) {
                runCatching { lenientJson.parseToJsonElement(value.content) as? JsonArray }.getOrNull() ?: value
            } else value
            else -> value
        }
    }

    private fun closeTruncatedJson(input: String): String {
        val stack = ArrayDeque<Char>()
        var inString = false
        var escape = false
        for (ch in input) {
            if (escape) {
                escape = false
                continue
            }
            if (ch == '\\' && inString) {
                escape = true
                continue
            }
            if (ch == '"') {
                inString = !inString
                continue
            }
            if (!inString) {
                when (ch) {
                    '{' -> stack.addLast('}')
                    '[' -> stack.addLast(']')
                    '}', ']' -> if (stack.lastOrNull() == ch) stack.removeLast()
                }
            }
        }
        if (stack.isEmpty() && !inString) return input
        return buildString {
            append(input.trimEnd().trimEnd(','))
            if (inString) append('"')
            while (stack.isNotEmpty()) append(stack.removeLast())
        }
    }

    private fun similarityScore(a: String, b: String): Double {
        if (a == b) return 1.0
        val aNorm = a.replace('_', '.')
        val bNorm = b.replace('_', '.')
        if (aNorm == bNorm) return 0.95
        if (bNorm.contains(aNorm) || aNorm.contains(bNorm)) return 0.7
        val aTokens = aNorm.split('.').toSet()
        val bTokens = bNorm.split('.').toSet()
        val inter = aTokens.intersect(bTokens).size
        val union = aTokens.union(bTokens).size.coerceAtLeast(1)
        return inter.toDouble() / union
    }
}
