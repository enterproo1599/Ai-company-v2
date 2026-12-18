package com.example.parity

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.tools.BrowserAndMediaToolExtension
import com.example.data.tools.CoreV5ToolExtension
import com.example.data.tools.ParitySuiteToolExtension
import com.example.data.tools.PlanAndProjectToolExtension
import com.example.domain.engine.AgentRuntime
import com.example.domain.engine.DelegationToolExtension
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.RoleCapabilityProfile
import com.example.domain.usecases.UnifiedSlashCommandRegistry
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ToolParityConformanceTest {

    private lateinit var db: AppDatabase
    private lateinit var engineer: EmployeeEntity

    @Before
    fun setup() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        engineer = EmployeeEntity(
            id = "emp_dev", departmentId = "dept_eng", name = "Dev", nameAr = "مطور",
            avatarSeed = "d", title = "Software Engineer", titleAr = "مهندس برمجيات", bio = "Bio",
            experienceYears = 7, expertiseJson = "[]", personality = "Calm", commStyle = "Direct",
            authority = "Code", allowedToolsJson = "[]", rolePrompt = "Engineer", status = EmployeeStatus.ACTIVE
        )
    }

    @After
    fun tearDown() {
        db.close()
    }

    @Test
    fun allV5ToolSpecs_haveDescriptionsAndJsonObjectSchemas() {
        val allSpecs = AgentRuntime.BUILTIN_CONTROL_TOOLS +
            CoreV5ToolExtension.TOOL_SPECS +
            BrowserAndMediaToolExtension.TOOL_SPECS +
            ParitySuiteToolExtension.TOOL_SPECS +
            PlanAndProjectToolExtension.TOOL_SPECS

        assertTrue("Expected >= 30 registered v5 tool specs, got ${allSpecs.size}", allSpecs.size >= 30)
        allSpecs.forEach { spec ->
            assertTrue("Blank tool name", spec.name.isNotBlank())
            assertTrue("Blank description for ${spec.name}", spec.description.isNotBlank())
            val parsed = Json.parseToJsonElement(spec.jsonSchema) as JsonObject
            assertEquals("Expected object schema for ${spec.name}", "object", parsed["type"]?.jsonPrimitive?.content)
        }
    }

    @Test
    fun roleCapabilityProfiles_restrictResearchFromShellAndGrantEngineerShell() {
        val researcher = RoleCapabilityProfile.inferForEmployee("emp_res", "Market Researcher")
        assertEquals(RoleCapabilityProfile.READ_ONLY_RESEARCH, researcher)
        assertFalse("shell.exec" in researcher.allowedTools)

        val eng = RoleCapabilityProfile.inferForEmployee("emp_dev", "Senior Software Engineer")
        assertEquals(RoleCapabilityProfile.ENGINEER, eng)
        assertTrue("shell.exec" in eng.allowedTools)
        assertTrue("file.multi_edit" in eng.allowedTools)
    }

    @Test
    fun kanbanBoardTools_createListUpdateAndMoveCards() = runTest {
        val ext = ParitySuiteToolExtension(null, db.agentV5Dao())
        val created = ext.handleTool(
            "p_board", "t1", engineer, "board.create",
            Json.parseToJsonElement("""{"title":"Ship v5","priority":"HIGH"}""") as JsonObject
        )
        assertNotNull(created)
        assertTrue(created!!.success)

        val cards = db.agentV5Dao().getKanbanCards("p_board")
        assertEquals(1, cards.size)
        val cardId = cards.first().id

        val moved = ext.handleTool(
            "p_board", "t1", engineer, "board.move",
            Json.parseToJsonElement("""{"card_id":"$cardId","column":"DONE"}""") as JsonObject
        )
        assertTrue(moved!!.success)
        assertEquals("DONE", db.agentV5Dao().getKanbanCard(cardId)?.column)

        val listed = ext.handleTool(
            "p_board", "t1", engineer, "board.list",
            Json.parseToJsonElement("""{"column":"DONE"}""") as JsonObject
        )
        assertTrue(listed!!.content.contains("Ship v5"))
    }

    @Test
    fun slashCommandRegistry_resolvesAllCoreCommands() {
        assertNotNull(UnifiedSlashCommandRegistry.match("/solo build csv"))
        assertNotNull(UnifiedSlashCommandRegistry.match("/project launch app"))
        assertNotNull(UnifiedSlashCommandRegistry.match("/plan refactor"))
        assertNotNull(UnifiedSlashCommandRegistry.match("/selftest"))
        assertTrue(UnifiedSlashCommandRegistry.formatHelp().contains("/model"))
    }

    @Test
    fun toolParityJsonAsset_existsAndHasValidEntries() {
        val file = File("src/main/assets/tool_parity.json").takeIf { it.exists() }
            ?: File("app/src/main/assets/tool_parity.json")
        assertTrue("Expected tool_parity.json asset at ${file.path}", file.exists())
        val root = Json.parseToJsonElement(file.readText()).jsonObject
        val entries = root["entries"]?.jsonArray
        assertNotNull("Missing 'entries' array in tool_parity.json", entries)
        assertTrue("Expected >= 30 parity entries", entries!!.size >= 30)
    }

    @Test
    fun delegationLimits_blockDepth2FanOutAndSelfCycle() = runTest {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ext = DelegationToolExtension(
            dagSchedulerProvider = { error("Should not be called when limit blocks delegation") },
            workspaceManager = com.example.data.tools.WorkspaceManager(File(ctx.cacheDir, "del_ws"), db)
        )
        val depthBlocked = ext.handleTool(
            "p1", "t1_sub_1_sub_2", engineer, "delegate.task",
            Json.parseToJsonElement("""{"tasks":[{"title":"A","goal":"B"}]}""") as JsonObject
        )
        assertFalse(depthBlocked!!.success)
        assertTrue(depthBlocked.content.contains("depth"))

        val fanoutBlocked = ext.handleTool(
            "p1", "t1", engineer, "delegate.task",
            Json.parseToJsonElement("""{"tasks":[{"title":"1","goal":"g"},{"title":"2","goal":"g"},{"title":"3","goal":"g"},{"title":"4","goal":"g"},{"title":"5","goal":"g"}]}""") as JsonObject
        )
        assertFalse(fanoutBlocked!!.success)
        assertTrue(fanoutBlocked.content.contains("maximum 4"))

        val cycleBlocked = ext.handleTool(
            "p1", "t1", engineer, "delegate.task",
            Json.parseToJsonElement("""{"tasks":[{"title":"Self","goal":"g","employee_id":"emp_dev"}]}""") as JsonObject
        )
        assertFalse(cycleBlocked!!.success)
        assertTrue(cycleBlocked.content.contains("cycle"))
    }
}
