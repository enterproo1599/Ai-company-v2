package com.example.parity

import com.example.data.tools.BrowserAndMediaToolExtension
import com.example.data.tools.CoreV5ToolExtension
import com.example.data.tools.ParitySuiteToolExtension
import com.example.data.tools.PlanAndProjectToolExtension
import com.example.domain.engine.AgentRuntime
import com.example.domain.engine.ToolsetResolver
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Verifies tool_parity.json active tools exist in main source code, have descriptions & valid
 * JSON object schemas where registered as ToolSpecs, and that @Covers annotations reference valid tools.
 */
class ToolCoverageTest {

    @Covers("file.read", "file.write", "file.edit", "shell.exec", "web.search", "web.read", "todo.manage", "task.complete", "ask_user", "tool.search", "company.handbook.read")
    @Test
    fun activeParityTools_areDeclaredInMainSourcesAndSpecsAreValid() {
        val parityFile = File("src/main/assets/tool_parity.json").takeIf { it.exists() }
            ?: File("app/src/main/assets/tool_parity.json")
        assertTrue("Missing tool_parity.json", parityFile.exists())

        val root = Json.parseToJsonElement(parityFile.readText()).jsonObject
        val entries = root["entries"]!!.jsonArray
        val activeTools = mutableSetOf<String>()
        for (el in entries) {
            val obj = el.jsonObject
            if (obj["status"]?.jsonPrimitive?.content == "ACTIVE") {
                obj["tools"]?.jsonArray?.forEach { t -> activeTools.add(t.jsonPrimitive.content) }
            }
        }
        assertTrue("Expected >= 40 active parity tools, got ${activeTools.size}", activeTools.size >= 40)

        val mainDir = File("src/main/java").takeIf { it.exists() } ?: File("app/src/main/java")
        val allMainCode = mainDir.walkTopDown()
            .filter { it.isFile && it.extension == "kt" }
            .joinToString("\n") { it.readText() }

        val missingFromMain = activeTools.filter { tool -> !allMainCode.contains("\"$tool\"") }
        assertTrue("Active tools missing from src/main/java: $missingFromMain", missingFromMain.isEmpty())

        val registeredSpecs = (AgentRuntime.BUILTIN_CONTROL_TOOLS +
            CoreV5ToolExtension.TOOL_SPECS +
            BrowserAndMediaToolExtension.TOOL_SPECS +
            ParitySuiteToolExtension.TOOL_SPECS +
            PlanAndProjectToolExtension.TOOL_SPECS +
            ToolsetResolver.TOOL_SEARCH_SPEC +
            ToolsetResolver.HANDBOOK_READ_SPEC).distinctBy { it.name }

        registeredSpecs.forEach { spec ->
            assertFalse("Blank description on ${spec.name}", spec.description.isBlank())
            val schema = Json.parseToJsonElement(spec.jsonSchema) as JsonObject
            assertEquals("Expected object schema on ${spec.name}", "object", schema["type"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun coversAnnotation_referencesOnlyKnownOrActiveToolNames() {
        val parityFile = File("src/main/assets/tool_parity.json").takeIf { it.exists() }
            ?: File("app/src/main/assets/tool_parity.json")
        val root = Json.parseToJsonElement(parityFile.readText()).jsonObject
        val known = mutableSetOf("tool.search", "company.handbook.read")
        root["entries"]!!.jsonArray.forEach { el ->
            el.jsonObject["tools"]?.jsonArray?.forEach { t -> known.add(t.jsonPrimitive.content) }
        }

        val testDir = File("src/test/java").takeIf { it.exists() } ?: File("app/src/test/java")
        val coversRegex = Regex("@Covers\\(([^)]*)\\)")
        val toolLiteral = Regex("\"([^\"]+)\"")
        val unknown = mutableListOf<String>()
        var count = 0
        testDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { f ->
            val text = f.readText()
            coversRegex.findAll(text).forEach { m ->
                toolLiteral.findAll(m.groupValues[1]).forEach { tm ->
                    count++
                    val name = tm.groupValues[1]
                    if (name !in known) unknown.add("${f.name}: $name")
                }
            }
        }
        assertTrue("Expected at least one @Covers annotation in src/test", count > 0)
        assertTrue("@Covers referenced unknown tool(s): $unknown", unknown.isEmpty())
    }
}
