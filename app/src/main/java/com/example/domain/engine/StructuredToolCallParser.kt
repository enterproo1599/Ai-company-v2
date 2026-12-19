package com.example.domain.engine

import com.example.domain.models.Part
import com.example.domain.models.ToolSpec
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

sealed class StructuredParseOutcome {
    data class ToolCalls(val calls: List<Part.ToolCall>) : StructuredParseOutcome()
    data class FinalAnswer(val answer: String) : StructuredParseOutcome()
    data class ValidationError(val message: String) : StructuredParseOutcome()
    data object NotStructured : StructuredParseOutcome()
}

/**
 * Deterministic structured-output parser & validator so models without native `toolCalling = true`
 * (or after automatic capability downgrade) can reliably issue single/multi tool calls and file writes.
 */
object StructuredToolCallParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val xmlToolCallRegex = Regex("<tool_call>\\s*(\\{.*?\\})\\s*</tool_call>", RegexOption.DOT_MATCHES_ALL)
    private val fencedJsonRegex = Regex("```(?:json)?\\s*([\\[{].*?[\\]}])\\s*```", setOf(RegexOption.DOT_MATCHES_ALL, RegexOption.IGNORE_CASE))

    fun parseAndValidate(
        raw: String,
        step: Int,
        allowedTools: List<ToolSpec>
    ): StructuredParseOutcome {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return StructuredParseOutcome.NotStructured

        // 1. Check <tool_call>...</tool_call> XML wrappers (common across Qwen/Hermes/NVIDIA NIM)
        val xmlMatches = xmlToolCallRegex.findAll(trimmed).toList()
        if (xmlMatches.isNotEmpty()) {
            val parsedCalls = mutableListOf<Part.ToolCall>()
            xmlMatches.forEachIndexed { idx, match ->
                val elem = parseJsonElementSafely(match.groupValues[1])
                if (elem is JsonObject) {
                    extractCallsFromObject(elem, step, idx + 1).let { parsedCalls.addAll(it) }
                }
            }
            return validateParsedCalls(parsedCalls, allowedTools)
        }

        // 2. Check fenced ```json blocks or embedded top-level JSON object/array
        val jsonCandidates = buildList {
            fencedJsonRegex.findAll(trimmed).forEach { add(it.groupValues[1].trim()) }
            extractTopLevelJsonSlice(trimmed)?.let { add(it) }
        }.distinct()

        for (candidate in jsonCandidates) {
            val element = parseJsonElementSafely(candidate) ?: continue
            when (element) {
                is JsonArray -> {
                    val calls = element.mapIndexedNotNull { idx, item ->
                        (item as? JsonObject)?.let { extractSingleCall(it, step, idx + 1) }
                    }
                    if (calls.isNotEmpty()) {
                        return validateParsedCalls(calls, allowedTools)
                    }
                }
                is JsonObject -> {
                    val action = element.str("action")?.lowercase().orEmpty()
                    if (action == "final") {
                        val answer = element.str("answer")
                            ?: element.str("output")
                            ?: element.str("content")
                            ?: element.str("summary")
                        if (!answer.isNullOrBlank()) {
                            return StructuredParseOutcome.FinalAnswer(answer.trim())
                        }
                    }

                    // Batch tool_calls array
                    val arrayCalls = element["tool_calls"]?.let { arr ->
                        runCatching { arr.jsonArray }.getOrNull()?.mapIndexedNotNull { idx, item ->
                            (item as? JsonObject)?.let { extractSingleCall(it, step, idx + 1) }
                        }
                    }.orEmpty()
                    if (arrayCalls.isNotEmpty()) {
                        return validateParsedCalls(arrayCalls, allowedTools)
                    }

                    // Direct single tool call or shorthand file_write
                    val directCalls = extractCallsFromObject(element, step, 1)
                    if (directCalls.isNotEmpty()) {
                        return validateParsedCalls(directCalls, allowedTools)
                    }

                    // If model explicitly claimed action=tool_call but omitted valid tool name -> validation feedback
                    if (action == "tool_call") {
                        return StructuredParseOutcome.ValidationError(
                            "Structured tool_call was missing a non-empty 'tool' name."
                        )
                    }
                }
                else -> Unit
            }
        }

        // If raw text explicitly looks like a malformed <tool_call> or JSON tool_call attempt
        if (trimmed.contains("<tool_call>") || trimmed.contains("\"action\"") && trimmed.contains("tool_call")) {
            return StructuredParseOutcome.ValidationError(
                "Malformed JSON in tool_call block. Output valid JSON matching {\"action\":\"tool_call\",\"tool\":\"...\",\"arguments\":{...}}."
            )
        }

        return StructuredParseOutcome.NotStructured
    }

    private fun extractCallsFromObject(obj: JsonObject, step: Int, index: Int): List<Part.ToolCall> {
        val action = obj.str("action")?.lowercase().orEmpty()
        // Handle file_write / write_file shorthand directly
        if (action == "file_write" || action == "write_file") {
            val path = obj.str("path") ?: obj.str("file") ?: obj.str("filename")
            val content = obj.str("content") ?: obj.str("text") ?: obj.str("body")
            val format = obj.str("format")
            if (!path.isNullOrBlank() && content != null) {
                val argsMap = buildMap<String, JsonElement> {
                    put("path", JsonPrimitive(path))
                    put("content", JsonPrimitive(content))
                    if (!format.isNullOrBlank()) put("format", JsonPrimitive(format))
                }
                return listOf(
                    Part.ToolCall(
                        id = "fallback_call_${step}_$index",
                        name = "file.write",
                        argumentsJson = JsonObject(argsMap).toString()
                    )
                )
            }
        }
        val single = extractSingleCall(obj, step, index)
        return listOfNotNull(single)
    }

    private fun extractSingleCall(obj: JsonObject, step: Int, index: Int): Part.ToolCall? {
        val action = obj.str("action")?.lowercase().orEmpty()
        val functionObj = obj["function"] as? JsonObject
        val toolName = (
            obj.str("tool")
                ?: obj.str("tool_name")
                ?: obj.str("name")
                ?: functionObj?.str("name")
            )?.trim().orEmpty()

        val hasToolIntent = action == "tool_call" ||
            action.isEmpty() && toolName.isNotEmpty() &&
            (obj.containsKey("arguments") || obj.containsKey("args") || obj.containsKey("params") || obj.containsKey("input") || functionObj != null)

        if (!hasToolIntent || toolName.isEmpty()) return null

        val rawArgsElement = obj["arguments"]
            ?: obj["args"]
            ?: obj["params"]
            ?: obj["input"]
            ?: functionObj?.get("arguments")

        val argsObject = when (rawArgsElement) {
            is JsonObject -> rawArgsElement
            is JsonPrimitive -> {
                val content = rawArgsElement.contentOrNull?.trim().orEmpty()
                if (content.startsWith("{")) {
                    parseJsonElementSafely(content) as? JsonObject ?: JsonObject(emptyMap())
                } else {
                    JsonObject(emptyMap())
                }
            }
            else -> JsonObject(emptyMap())
        }

        return Part.ToolCall(
            id = "fallback_call_${step}_$index",
            name = toolName,
            argumentsJson = argsObject.toString()
        )
    }

    private fun validateParsedCalls(
        calls: List<Part.ToolCall>,
        allowedTools: List<ToolSpec>
    ): StructuredParseOutcome {
        if (calls.isEmpty()) return StructuredParseOutcome.NotStructured
        if (allowedTools.isEmpty()) return StructuredParseOutcome.ToolCalls(calls)

        val specByName = allowedTools.associateBy { it.name }
        val normalizedCalls = mutableListOf<Part.ToolCall>()
        for (call in calls) {
            val spec = resolveToolSpec(call.name, specByName, allowedTools)
                ?: return StructuredParseOutcome.ValidationError(
                    ToolCallRepair.formatUnknownToolError(call.name, allowedTools.map { it.name })
                )
            val repaired = ToolCallRepair.repairArguments(call.argumentsJson, spec)
            val canonicalCall = call.copy(name = spec.name, argumentsJson = repaired.argumentsJson)
            val reqFields = extractRequiredFields(spec.jsonSchema)
            if (reqFields.isNotEmpty()) {
                val argsObj = parseJsonElementSafely(canonicalCall.argumentsJson) as? JsonObject ?: JsonObject(emptyMap())
                val missing = reqFields.filter { key ->
                    val el = argsObj[key]
                    el == null || (el is JsonPrimitive && el.isString && el.content.isBlank())
                }
                if (missing.isNotEmpty()) {
                    return StructuredParseOutcome.ValidationError(
                        "Tool '${canonicalCall.name}' missing required argument(s): ${missing.joinToString(", ")}."
                    )
                }
            }
            normalizedCalls.add(canonicalCall)
        }
        return StructuredParseOutcome.ToolCalls(normalizedCalls)
    }

    private fun resolveToolSpec(
        rawName: String,
        specByName: Map<String, ToolSpec>,
        allowedTools: List<ToolSpec>
    ): ToolSpec? {
        val trimmed = rawName.trim()
        specByName[trimmed]?.let { return it }

        val alias = when (trimmed.lowercase()) {
            "file_write", "write_file" -> "file.write"
            "file_read", "read_file" -> "file.read"
            "web_search", "search_web" -> "web.search"
            "web_read", "web_fetch", "fetch_url" -> "web.read"
            "calc", "calculator" -> "calc.eval"
            "kb_search", "knowledge_search" -> "kb.search"
            else -> trimmed.replace('_', '.')
        }
        specByName[alias]?.let { return it }

        val collapsedRaw = trimmed.lowercase().replace("_", ".")
        return allowedTools.firstOrNull { spec ->
            spec.name.lowercase().replace("_", ".") == collapsedRaw
        }
    }

    private fun extractRequiredFields(schemaJson: String): List<String> {
        val obj = parseJsonElementSafely(schemaJson) as? JsonObject ?: return emptyList()
        return obj["required"]?.let { el ->
            runCatching { el.jsonArray.mapNotNull { it.jsonPrimitive.contentOrNull } }.getOrDefault(emptyList())
        }.orEmpty()
    }

    private fun parseJsonElementSafely(raw: String): JsonElement? {
        val direct = runCatching { json.parseToJsonElement(raw.trim()) }.getOrNull()
        if (direct != null) return direct
        val (repaired, _) = ToolCallRepair.repairJsonText(raw)
        return runCatching { json.parseToJsonElement(repaired) }.getOrNull()
    }

    private fun extractTopLevelJsonSlice(raw: String): String? {
        val objStart = raw.indexOf('{')
        val objEnd = raw.lastIndexOf('}')
        val arrStart = raw.indexOf('[')
        val arrEnd = raw.lastIndexOf(']')
        return when {
            objStart >= 0 && objEnd > objStart && (arrStart < 0 || objStart < arrStart) ->
                raw.substring(objStart, objEnd + 1)
            arrStart >= 0 && arrEnd > arrStart ->
                raw.substring(arrStart, arrEnd + 1)
            else -> null
        }
    }

    private fun JsonObject.str(key: String): String? =
        (this[key] as? JsonPrimitive)?.contentOrNull
}
