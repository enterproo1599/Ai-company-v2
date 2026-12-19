package com.example.domain.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.providers.AnthropicProvider
import com.example.data.providers.AnthropicSseParser
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.CompanySeedData
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.data.room.entity.ProviderEntity
import com.example.data.room.entity.SkillEntity
import com.example.data.security.KeyVault
import com.example.domain.models.ChatMessage
import com.example.domain.models.LlmRequest
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.StreamEvent
import com.example.domain.models.ToolSpec
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PhaseBPromptAndToolsTest {

    private lateinit var db: AppDatabase
    private lateinit var workspaceDir: File
    private lateinit var rulesManager: RulesManager
    private lateinit var hookEngine: HookEngine
    private val emp = CompanySeedData.employees().first { it.id == "emp_swe" }

    private class MemoryVault : KeyVault {
        override suspend fun saveKey(alias: String, plainKey: String) {}
        override suspend fun getKey(alias: String): String? = "sk-test"
        override suspend fun deleteKey(alias: String) {}
        override suspend fun hasKey(alias: String): Boolean = true
        override suspend fun getMaskedPreview(alias: String): String? = "••••"
    }

    @Before
    fun setup() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        workspaceDir = File(ctx.cacheDir, "phaseb_ws_${System.nanoTime()}").apply { mkdirs() }
        rulesManager = RulesManager(db.storageDao(), workspaceDir)
        hookEngine = HookEngine(db.agentV5Dao(), db.storageDao(), rulesManager, workspaceDir)
    }

    @After
    fun tearDown() {
        db.close()
        workspaceDir.deleteRecursively()
    }

    @Test
    fun promptKernel_hasStrictStaticFirstOrder_noTimestamps_andNoRapidExecution() {
        val prompt = PromptKernel.build(
            PromptKernelInput(
                employee = emp,
                allowedToolsetGroups = listOf("core", "docs"),
                companyHandbook = "Company rule A. ".repeat(200),
                pinnedRules = "Never leak keys.",
                skills = listOf(
                    SkillEntity(id = "s2", name = "zeta", description = "Zeta desc", category = "global", markdownBody = "body", updatedAt = 1L),
                    SkillEntity(id = "s1", name = "alpha", description = "Alpha desc", category = "global", markdownBody = "body", updatedAt = 1L)
                ),
                frozenMemories = listOf(
                    EmployeeMemoryEntity(1L, emp.id, "lesson", "Prefer small diffs.", 1L)
                ),
                runtimeFacts = RuntimeFacts(
                    backendName = "internal_sandbox",
                    pythonVersion = "3.11",
                    workspacePath = "proj_1",
                    dateTimeZone = "2026-12-18T11:00Z"
                ),
                goal = "Create a file report.md summarizing metrics."
            )
        )

        assertEquals(
            listOf("policy", "role", "rules", "skill_index", "memory_snapshot", "runtime_facts", "task"),
            prompt.sectionOrder
        )
        assertTrue(prompt.staticPrefix.contains("Orient first:"))
        assertTrue(prompt.staticPrefix.contains("company.handbook.read"))
        assertFalse("Static prefix must not contain timestamps", prompt.staticPrefix.contains("2026-12-18"))
        assertTrue("Dynamic suffix holds runtime facts", prompt.dynamicSuffix.contains("2026-12-18"))
        assertFalse("Must not contain removed RAPID EXECUTION rule", prompt.fullSystemPrompt.contains("RAPID EXECUTION"))
        // Sorted skill index
        assertTrue(prompt.staticPrefix.indexOf("- alpha") < prompt.staticPrefix.indexOf("- zeta"))
        // Single-file hint triggers only for single deliverable
        assertTrue(prompt.dynamicSuffix.contains("single deliverable"))
        assertFalse(TaskClassifier.isSingleFileDeliverable("Debug and fix failing test suite across multiple files"))
        // Blanket RAPID EXECUTION also absent from legacy PromptAssembler
        val legacy = PromptAssembler.assemble(PromptAssemblyRequest(CompanySeedData.defaultHandbook, emp))
        assertFalse(legacy.systemPrompt.contains("RAPID EXECUTION"))
    }

    @Test
    fun cachePrefixStability_andAnthropicCacheControlAndUsageTokens() {
        val baseInput = PromptKernelInput(
            employee = emp,
            allowedToolsetGroups = listOf("core"),
            companyHandbook = "Core policy handbook text. ".repeat(120),
            pinnedRules = "Keep answers truthful. ".repeat(50),
            skills = listOf(SkillEntity(id = "s1", name = "code_check", description = "Check code", category = "global", markdownBody = "b", updatedAt = 1L)),
            frozenMemories = listOf(EmployeeMemoryEntity(1L, emp.id, "rule", "Run tests first.", 1L)),
            runtimeFacts = RuntimeFacts(budgetRemainingUsd = 1.00, dateTimeZone = "T1"),
            goal = "Fix bug A"
        )
        val p1 = PromptKernel.build(baseInput)
        val p2 = PromptKernel.build(
            baseInput.copy(
                runtimeFacts = RuntimeFacts(budgetRemainingUsd = 0.72, dateTimeZone = "T2"),
                todoChecklist = "- [done] step 1",
                goal = "Fix bug A (step 2)"
            )
        )
        assertEquals("Static prefix must be byte-identical across turns", p1.staticPrefix, p2.staticPrefix)

        val provider = AnthropicProvider(
            provider = ProviderEntity("p_a", ProviderType.ANTHROPIC, "Anthropic", "https://api.anthropic.com", "k", true),
            keyVault = MemoryVault(),
            httpClient = OkHttpClient(),
            rateLimiter = ProviderRateLimiter()
        )
        // Large system prompt >= 4096 chars gets cache_control on static block only
        val longStatic = p1.staticPrefix + "\n" + "Stable rule padding. ".repeat(220)
        val fullSys = "$longStatic\n\n## 6. RUNTIME FACTS\nbackend: sandbox"
        val bigTools = (1..20).map { i ->
            ToolSpec("tool_$i", "Detailed description for tool $i ".repeat(8), """{"type":"object","properties":{"arg":{"type":"string"}}}""")
        }
        val payload = Json.parseToJsonElement(
            provider.buildChatPayload(
                LlmRequest("claude-3-5-sonnet-latest", listOf(ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(fullSys)))), tools = bigTools),
                stream = true
            )
        ).jsonObject
        val sysBlocks = payload["system"] as JsonArray
        assertEquals(2, sysBlocks.size)
        assertEquals("ephemeral", sysBlocks[0].jsonObject["cache_control"]?.jsonObject?.get("type")?.jsonPrimitive?.content)
        assertNull(sysBlocks[1].jsonObject["cache_control"])
        val toolsArr = payload["tools"]!!.jsonArray
        assertEquals("ephemeral", toolsArr.last().jsonObject["cache_control"]?.jsonObject?.get("type")?.jsonPrimitive?.content)

        // Small system prompt stays plain string without cache_control
        val smallPayload = Json.parseToJsonElement(
            provider.buildChatPayload(
                LlmRequest("claude-3-5-sonnet-latest", listOf(ChatMessage(MessageRole.SYSTEM, listOf(Part.Text("Short."))))),
                stream = true
            )
        ).jsonObject
        assertEquals("Short.", smallPayload["system"]!!.jsonPrimitive.content)

        // SSE parser emits cacheReadTokens and cacheWriteTokens
        val parser = AnthropicSseParser(1000, 3.0, 15.0)
        parser.onEvent("message_start", """{"type":"message_start","message":{"usage":{"input_tokens":100,"cache_creation_input_tokens":400,"cache_read_input_tokens":1500,"output_tokens":0}}}""")
        parser.onEvent("message_delta", """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":60}}""")
        val events = parser.onEvent("message_stop", """{"type":"message_stop"}""")
        val usage = events.filterIsInstance<StreamEvent.Usage>().single()
        assertEquals(2000, usage.inTokens)
        assertEquals(60, usage.outTokens)
        assertEquals(1500, usage.cacheReadTokens)
        assertEquals(400, usage.cacheWriteTokens)
    }

    @Test
    fun toolsetResolver_capsAt24_andUnlocksDeferredViaToolSearch() {
        val manyTools = (1..36).map { i ->
            val name = when {
                i <= 12 -> "file.op$i"
                i <= 18 -> "browser.op$i"
                i <= 24 -> "board.op$i"
                i <= 30 -> "cron.op$i"
                else -> "media.op$i"
            }
            ToolSpec(name, "Performs $name operation", """{"type":"object","properties":{}}""")
        } + listOf(
            ToolSpec("file.read", "Read", """{"type":"object"}"""),
            ToolSpec("file.write", "Write", """{"type":"object"}"""),
            ToolSpec("todo.manage", "Todo", """{"type":"object"}"""),
            ToolSpec("task.complete", "Done", """{"type":"object"}"""),
            ToolSpec("ask_user", "Ask", """{"type":"object"}""")
        )

        val first = ToolsetResolver.resolve(manyTools, "Read a local file and update summary")
        assertTrue("Expected <= 24 active tools, got ${first.activeTools.size}", first.activeTools.size <= ToolsetResolver.MAX_TOOLS_PER_REQUEST)
        assertTrue("tool.search must always be included", first.activeTools.any { it.name == "tool.search" })
        assertTrue("Expected deferred tools to exist", first.deferredTools.isNotEmpty())
        assertTrue("media.op31 should be deferred initially", first.deferredTools.any { it.name == "media.op31" })

        val matches = ToolsetResolver.searchDeferred("media video", first.deferredTools)
        assertTrue(matches.any { it.name == "media.op31" })

        val second = ToolsetResolver.resolve(manyTools, "Read a local file", unlockedToolNames = setOf("media.op31"))
        assertTrue(second.activeTools.size <= ToolsetResolver.MAX_TOOLS_PER_REQUEST)
        assertTrue("Unlocked tool should appear in active tools", second.activeTools.any { it.name == "media.op31" })
        assertEquals(second.activeTools.map { it.name }.sorted(), second.activeTools.map { it.name })
    }

    @Test
    fun toolCallRepair_handles20MalformedSamples_aliasesCoercionAndUnknownTool() {
        val fileWriteSpec = ToolSpec(
            name = "file.write",
            description = "Write file",
            jsonSchema = """{"type":"object","properties":{"path":{"type":"string"},"content":{"type":"string"},"append":{"type":"boolean"},"limit":{"type":"integer"},"tags":{"type":"array"}},"required":["path","content"]}"""
        )
        val shellSpec = ToolSpec(
            name = "shell.exec",
            description = "Run shell",
            jsonSchema = """{"type":"object","properties":{"command":{"type":"string"},"timeout":{"type":"integer"}},"required":["command"]}"""
        )
        val specs = listOf(fileWriteSpec, shellSpec)

        val malformedArgsSamples = listOf(
            """{"path":"a.txt","content":"hi",}""", // 1 trailing comma
            """{'path':'a.txt','content':'hi'}""", // 2 single quotes
            """{path:"a.txt",content:"hi"}""", // 3 unquoted keys
            """{"path":"a.txt","content":"hi"""", // 4 truncated brace & quote
            """{"path":"a.txt","content":"hi","tags":["x","y"""", // 5 truncated array+obj
            """"{\"path\":\"a.txt\",\"content\":\"hi\"}"""", // 6 string-wrapped JSON
            """{"file_path":"a.txt","content":"hi"}""", // 7 alias file_path
            """{"filename":"a.txt","text":"hi"}""", // 8 alias filename + text
            """{"file":"a.txt","body":"hi"}""", // 9 alias file + body
            """{"filepath":"a.txt","data":"hi"}""", // 10 alias filepath + data
            """{"path":"a.txt","content":"hi","append":"true"}""", // 11 bool coercion
            """{"path":"a.txt","content":"hi","limit":"42"}""", // 12 int coercion
            """{"path":"a.txt","content":"hi","tags":"[\"a\",\"b\"]"}""", // 13 array coercion
            """{'file_path':'a.txt', 'body':'hi',}""", // 14 combined single quotes + alias + trailing comma
            """{file_path:"a.txt", text:"hi", append:"false",}""" // 15 combined bare keys + alias + coerce
        )
        malformedArgsSamples.forEachIndexed { idx, sample ->
            val repaired = ToolCallRepair.repairArguments(sample, fileWriteSpec)
            val parsed = Json.parseToJsonElement(repaired.argumentsJson) as JsonObject
            assertTrue("Sample #${idx + 1} missing path: $repaired", parsed["path"]?.jsonPrimitive?.content == "a.txt")
            assertTrue("Sample #${idx + 1} missing content: $repaired", parsed["content"]?.jsonPrimitive?.content == "hi")
        }

        // 16-20: StructuredToolCallParser across XML <tool_call>, fenced JSON, cmd alias, shorthand, unknown tool
        val s16 = StructuredToolCallParser.parseAndValidate("""<tool_call>{"name":"file_write","arguments":{"file_path":"b.md","text":"hello",}}</tool_call>""", 1, specs)
        assertTrue("Sample 16 failed: $s16", s16 is StructuredParseOutcome.ToolCalls && s16.calls.single().name == "file.write")

        val s17 = StructuredToolCallParser.parseAndValidate("""<tool_call>{name:'shell.exec',args:{cmd:'ls -la'}}</tool_call>""", 1, specs)
        assertTrue("Sample 17 failed: $s17", s17 is StructuredParseOutcome.ToolCalls && s17.calls.single().name == "shell.exec")

        val s18 = StructuredToolCallParser.parseAndValidate("```json\n{\"action\":\"file_write\",\"filename\":\"c.txt\",\"body\":\"ok\"}\n```", 1, specs)
        assertTrue("Sample 18 failed: $s18", s18 is StructuredParseOutcome.ToolCalls)

        val s19 = StructuredToolCallParser.parseAndValidate("""{"action":"tool_call","tool":"shell_exec","params":{"cmd":"pwd","timeout":"30"}}""", 1, specs)
        assertTrue("Sample 19 failed: $s19", s19 is StructuredParseOutcome.ToolCalls && s19.calls.single().argumentsJson.contains("30"))

        val s20 = StructuredToolCallParser.parseAndValidate("""{"action":"tool_call","tool":"file.writ","arguments":{"path":"x"}}""", 1, specs)
        assertTrue("Sample 20 should suggest closest tool", s20 is StructuredParseOutcome.ValidationError && s20.message.contains("Did you mean") && s20.message.contains("file.write"))

        val formatted = ToolCallRepair.formatToolError("file.read", "No such file or directory: missing.txt", workspaceDir)
        assertTrue(formatted.startsWith("ERROR:"))
        assertTrue(formatted.contains("\nHINT:"))
    }

    @Test
    fun loopAndStallDetection_emitSoftWarningsWithoutPausing() = runTest {
        val post = hookEngine.postToolUse("run_loop", "p1", "t1", emp.id, "file.read", "same output", true, repeatCount = 3)
        assertEquals("You repeated file.read three times with the same result. Change approach.", post.loopWarning)

        // Add an open todo so stall detection fires at 6 steps without progress
        db.agentV5Dao().upsertTodos(
            listOf(
                com.example.data.room.entity.AgentTodoEntity(
                    id = "solo:run_loop:1", scopeKey = "solo:run_loop", itemId = "1",
                    text = "Write report", status = "in_progress", note = null, sortOrder = 0, updatedAt = 1L
                )
            )
        )
        assertNull(hookEngine.evaluateStallWarning("run_loop", "p1", "t1", emp.id, "solo:run_loop", 5))
        val stall = hookEngine.evaluateStallWarning("run_loop", "p1", "t1", emp.id, "solo:run_loop", 6)
        assertEquals("You are not making progress; state the blocker, then try a different approach or call ask_user.", stall)
        assertTrue("Soft warnings must not pause run via hard violation count", db.agentV5Dao().countViolationsForRun("run_loop") == 2)
    }

    @Test
    fun verifierGate_rejectsClaimedPassWhenTestsOrFilesFail() = runTest {
        val badJson = File(workspaceDir, "broken.json").apply { writeText("{not valid json") }
        val jsonCheck = VerifierGate.verifyFile(badJson)
        assertFalse(jsonCheck.passed)

        val emptyFile = File(workspaceDir, "empty.txt").apply { writeText("") }
        assertFalse(VerifierGate.verifyFile(emptyFile).passed)

        val validCsv = File(workspaceDir, "ok.csv").apply { writeText("a,b\n1,2\n") }
        assertTrue(VerifierGate.verifyFile(validCsv).passed)

        val fakeFailingBackend = object : ExecutionBackend {
            override val backendName = "fake"
            override val capabilitiesNote = "fake"
            override suspend fun healthCheck() = Result.success("ok")
            override suspend fun exec(cmd: String, cwd: File?, timeoutS: Int) = ExecResult(exitCode = 1, stdout = "", stderr = "AssertionError", durationMs = 10L, backend = "fake", timedOut = false)
            override suspend fun startJob(cmd: String, cwd: File?) = Result.failure<JobHandle>(UnsupportedOperationException())
            override suspend fun readJob(handle: JobHandle, sinceOffset: Int) = Result.failure<JobChunk>(UnsupportedOperationException())
            override suspend fun killJob(handle: JobHandle) = Result.success(true)
        }
        val testCmd = VerifierGate.detectTestCommand(workspaceDir, "test_command: pytest -q")
        assertEquals("pytest -q", testCmd)
        val cmdRes = VerifierGate.verifyTestCommand(testCmd!!, workspaceDir, fakeFailingBackend)
        assertFalse(cmdRes.passed)

        val stopVerdict = hookEngine.evaluateStopGate(
            runId = "run_ver",
            projectId = "p1",
            taskId = "t1",
            employeeId = emp.id,
            todoScopeKey = "solo:run_ver",
            finalText = "All tests passed!",
            completionEvidence = CompletionEvidence("All tests passed!", files = listOf("broken.json")),
            traceEntries = emptyList(),
            userLanguageHint = "en",
            toolsAvailable = true,
            priorNudgeCount = 0,
            verifierResults = listOf(jsonCheck, cmdRes)
        )
        assertTrue("Expected StopVerdict.Nudge when independent verifier fails, got $stopVerdict", stopVerdict is StopVerdict.Nudge)
        val nudge = stopVerdict as StopVerdict.Nudge
        assertTrue(nudge.reason.contains("verify.file"))
        assertTrue(nudge.reason.contains("verify.run_tests"))
    }
}
