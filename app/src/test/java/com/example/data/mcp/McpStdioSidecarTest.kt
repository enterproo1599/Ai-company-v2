package com.example.data.mcp

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.security.KeyVault
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.OkHttpClient
import okhttp3.Request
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
import java.net.ServerSocket
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class McpStdioSidecarTest {

    private lateinit var db: AppDatabase
    private lateinit var sidecarProc: Process
    private lateinit var sidecarUrl: String
    private val testToken = "test_sidecar_bearer_token"
    private lateinit var tempWs: File
    private lateinit var adapter: McpToolRegistryAdapter

    private class InMemoryKeyVault : KeyVault {
        private val map = mutableMapOf<String, String>()
        override suspend fun saveKey(alias: String, plainKey: String) { map[alias] = plainKey }
        override suspend fun getKey(alias: String): String? = map[alias]
        override suspend fun deleteKey(alias: String) { map.remove(alias) }
        override suspend fun hasKey(alias: String): Boolean = map.containsKey(alias)
        override suspend fun getMaskedPreview(alias: String): String? = map[alias]?.let { "••••${it.takeLast(4)}" }
    }

    private fun findFreePort(): Int = ServerSocket(0).use { it.localPort }

    private fun waitForHealth(url: String, http: OkHttpClient) {
        val deadline = System.currentTimeMillis() + 8_000L
        while (System.currentTimeMillis() < deadline) {
            val ok = runCatching {
                http.newCall(Request.Builder().url("$url/health").get().build()).execute().use { it.isSuccessful }
            }.getOrDefault(false)
            if (ok) return
            Thread.sleep(100)
        }
        error("Sidecar did not become healthy at $url")
    }

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tempWs = java.nio.file.Files.createTempDirectory("mcp_sidecar_ws").toFile()
        val sidecarScript = File("src/main/assets/termux_agent_server.py").absoluteFile
        val port = findFreePort()
        sidecarUrl = "http://127.0.0.1:$port"

        val pb = ProcessBuilder("python3", sidecarScript.absolutePath)
        pb.environment()["AI_COMPANY_HOST"] = "127.0.0.1"
        pb.environment()["AI_COMPANY_PORT"] = port.toString()
        pb.environment()["AI_COMPANY_TOKEN"] = testToken
        pb.environment()["AI_COMPANY_WORKSPACE"] = tempWs.absolutePath
        pb.redirectErrorStream(true)
        sidecarProc = pb.start()

        val http = OkHttpClient.Builder().readTimeout(10, TimeUnit.SECONDS).build()
        waitForHealth(sidecarUrl, http)
        adapter = McpToolRegistryAdapter(db, InMemoryKeyVault(), McpHttpClient(http))
    }

    @After
    fun tearDown() {
        sidecarProc.destroyForcibly()
        tempWs.deleteRecursively()
        db.close()
    }

    @Test
    fun spawnsStdioEchoServerWithAllowlistAndFirstUseApproval() = runTest {
        val echoScript = File("src/test/resources/mcp_echo_server.py").absoluteFile
        assertTrue("Echo server script must exist", echoScript.exists())

        val server = adapter.spawnAndRegisterStdioServer(
            name = "echo",
            sidecarBaseUrl = sidecarUrl,
            command = "python3",
            args = listOf(echoScript.absolutePath),
            sidecarToken = testToken,
            toolAllowlist = setOf("say"),
            requireFirstUseApproval = true
        ).getOrThrow()

        assertEquals(McpToolRegistryAdapter.TRANSPORT_STDIO_SIDECAR, server.transport)

        val specs = adapter.getDynamicMcpToolSpecs()
        assertEquals(1, specs.size)
        assertEquals("mcp.echo.say", specs.first().name)
        assertEquals(1, adapter.getToolTier(server.id, "say"))

        val emp = EmployeeEntity(
            id = "emp_test",
            departmentId = "dept_eng",
            name = "Tester",
            nameAr = "مختبر",
            avatarSeed = "tester",
            title = "Engineer",
            titleAr = "مهندس",
            bio = "Test engineer",
            experienceYears = 5,
            expertiseJson = """["Testing"]""",
            personality = "Thorough",
            commStyle = "Concise",
            authority = "Tests",
            allowedToolsJson = """["mcp.echo.say"]""",
            rolePrompt = "Test",
            status = com.example.domain.models.EmployeeStatus.ACTIVE
        )

        // First-use approval gate blocks tier-1 tool until approved
        val gated = adapter.handleTool("proj1", "task1", emp, "mcp.echo.say", buildJsonObject { put("text", "hi") })
        assertNotNull(gated)
        assertFalse(gated!!.success)
        assertTrue(gated.content.contains("APPROVAL_REQUIRED"))

        // Allowlist blocks non-allowlisted tool
        val blocked = adapter.handleTool("proj1", "task1", emp, "mcp.echo.blocked_op", buildJsonObject {})
        assertNotNull(blocked)
        assertFalse(blocked!!.success)
        assertTrue(blocked.content.contains("allowlist"))

        // After first-use approval, real stdio JSON-RPC call succeeds
        adapter.approveToolFirstUse(server.id, "say")
        val ok = adapter.handleTool("proj1", "task1", emp, "mcp.echo.say", buildJsonObject { put("text", "hello") })
        assertNotNull(ok)
        assertTrue("Expected success but got: ${ok!!.content}", ok.success)
        assertEquals("echo:hello", ok.content)

        // Cleanup terminates child process cleanly
        adapter.deleteServer(server.id)
    }
}
