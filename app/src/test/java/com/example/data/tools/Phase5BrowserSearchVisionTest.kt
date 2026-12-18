package com.example.data.tools

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.McpServerEntity
import com.example.domain.models.EmployeeStatus
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase5BrowserSearchVisionTest {

    private lateinit var db: AppDatabase
    private lateinit var ws: File
    private lateinit var employee: EmployeeEntity

    @Before
    fun setup() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java).allowMainThreadQueries().build()
        ws = File(ctx.cacheDir, "phase5_${System.nanoTime()}").apply { mkdirs() }
        employee = EmployeeEntity(
            id = "emp_res", departmentId = "dept_res", name = "Lina", nameAr = "لينا",
            avatarSeed = "l", title = "Researcher", titleAr = "باحثة", bio = "Bio",
            experienceYears = 6, expertiseJson = "[]", personality = "Analytical", commStyle = "Clear",
            authority = "Research", allowedToolsJson = "[]", rolePrompt = "Research", status = EmployeeStatus.ACTIVE
        )
    }

    @After
    fun tearDown() {
        db.close()
        ws.deleteRecursively()
    }

    private fun obj(raw: String) = Json.parseToJsonElement(raw) as JsonObject

    @Test
    fun browserUrlValidator_blocksSsrfAndPublicCleartext() {
        val ext = BrowserAndMediaToolExtension(null, ws, db.storageDao(), db.hermesDao(), OkHttpClient(), DefaultRichFileWriteHook())
        assertTrue(ext.validateBrowserUrl("https://example.com").isSuccess)
        assertTrue(ext.validateBrowserUrl("http://127.0.0.1:8080/admin").isFailure)
        assertTrue(ext.validateBrowserUrl("http://example.com").isFailure)
        assertTrue(ext.validateBrowserUrl("file:///etc/passwd").isFailure)
    }

    @Test
    fun browserEval_isDisabledByDefault() = runTest {
        val ext = BrowserAndMediaToolExtension(null, ws, db.storageDao(), db.hermesDao(), OkHttpClient(), DefaultRichFileWriteHook())
        val out = ext.handleTool("p1", "t1", employee, "browser.eval", obj("""{"script":"1+1"}"""))
        assertTrue(out != null && !out.success && out.content.contains("disabled by default"))
    }

    @Test
    fun imageView_checksVisionCapabilityAndLoadsWorkspaceImage() = runTest {
        val imgFile = File(ws, "projects/p1/sample.png").apply {
            parentFile?.mkdirs()
            writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 1, 2, 3))
        }
        val noVision = BrowserAndMediaToolExtension(null, ws, db.storageDao(), db.hermesDao(), OkHttpClient(), DefaultRichFileWriteHook()) { false }
        val denied = noVision.handleTool("p1", "t1", employee, "image.view", obj("""{"path":"sample.png"}"""))
        assertTrue(denied != null && !denied.success && denied.content.contains("vision capability"))

        val withVision = BrowserAndMediaToolExtension(null, ws, db.storageDao(), db.hermesDao(), OkHttpClient(), DefaultRichFileWriteHook()) { true }
        val ok = withVision.handleTool("p1", "t1", employee, "image.view", obj("""{"path":"sample.png"}"""))
        assertTrue(ok != null && ok.success && ok.content.contains("image/png"))
        assertFalse(imgFile.name.isBlank())
    }

    @Test
    fun mcpListServers_returnsConfiguredServers() = runTest {
        db.hermesDao().upsertMcpServer(
            McpServerEntity(
                id = "m1", name = "GitHub MCP", url = "https://mcp.example.com",
                enabled = true, lastStatus = "CONNECTED", createdAt = System.currentTimeMillis()
            )
        )
        val ext = BrowserAndMediaToolExtension(null, ws, db.storageDao(), db.hermesDao(), OkHttpClient(), DefaultRichFileWriteHook())
        val out = ext.handleTool("p1", "t1", employee, "mcp.list_servers", obj("{}"))
        assertTrue(out != null && out.success && out.content.contains("GitHub MCP"))
    }
}
