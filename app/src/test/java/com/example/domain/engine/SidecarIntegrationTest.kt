package com.example.domain.engine

import com.example.parity.Covers
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.net.ServerSocket
import java.nio.file.Files
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class SidecarIntegrationTest {

    private lateinit var tempWorkspace: File
    private lateinit var tempLogFile: File
    private var serverProcess: Process? = null
    private var port: Int = 0
    private val token = "test_sidecar_secret_token_e4"
    private val client = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .build()

    @Before
    fun setUp() {
        tempWorkspace = Files.createTempDirectory("sidecar_int_ws").toFile()
        tempLogFile = File(tempWorkspace, ".sidecar_test.log")
        port = ServerSocket(0).use { it.localPort }

        val script = File("src/main/assets/termux_agent_server.py").takeIf { it.exists() }
            ?: File("app/src/main/assets/termux_agent_server.py")
        assertTrue("Missing termux_agent_server.py asset", script.exists())

        val pb = ProcessBuilder("python3", script.absolutePath)
        pb.environment()["AI_COMPANY_HOST"] = "127.0.0.1"
        pb.environment()["AI_COMPANY_PORT"] = port.toString()
        pb.environment()["AI_COMPANY_TOKEN"] = token
        pb.environment()["AI_COMPANY_WORKSPACE"] = tempWorkspace.absolutePath
        pb.environment()["AI_COMPANY_LOG"] = tempLogFile.absolutePath
        pb.redirectErrorStream(true)
        serverProcess = pb.start()

        val backend = TermuxHttpSidecarBackend(
            httpClient = client,
            baseUrlProvider = { "http://127.0.0.1:$port" },
            bearerTokenProvider = { token }
        )
        var ready = false
        runBlocking {
            repeat(30) {
                if (backend.healthCheck().isSuccess) {
                    ready = true
                    return@runBlocking
                }
                Thread.sleep(100)
            }
        }
        assertTrue("Real python3 sidecar did not become healthy on port $port", ready)
    }

    @After
    fun tearDown() {
        serverProcess?.destroyForcibly()
        serverProcess?.waitFor(2, TimeUnit.SECONDS)
        tempWorkspace.deleteRecursively()
    }

    @Covers("shell.exec")
    @Test
    fun healthExecTimeoutAndAuthRejection_workAgainstRealPythonSidecar() = runBlocking {
        val backend = TermuxHttpSidecarBackend(
            httpClient = client,
            baseUrlProvider = { "http://127.0.0.1:$port" },
            bearerTokenProvider = { token }
        )

        val health = backend.healthCheck().getOrThrow()
        assertTrue(health.contains("\"version\": \"6.0\"") || health.contains("\"version\":\"6.0\""))

        // Wrong token must return 401
        val unauthReq = Request.Builder()
            .url("http://127.0.0.1:$port/exec")
            .header("Authorization", "Bearer wrong_token")
            .post("""{"command":"echo nope"}""".toRequestBody("application/json".toMediaType()))
            .build()
        client.newCall(unauthReq).execute().use { resp ->
            assertEquals(401, resp.code)
        }

        // Valid /exec returns stdout + exit 0
        val ok = backend.exec("echo sidecar_hello", cwd = tempWorkspace, timeoutS = 10)
        assertEquals(0, ok.exitCode)
        assertTrue(ok.stdout.contains("sidecar_hello"))

        // Timeout kills process group promptly
        val timed = backend.exec("python3 -c 'import time; time.sleep(10)'", cwd = tempWorkspace, timeoutS = 1)
        assertTrue(timed.timedOut)
        assertEquals(-1, timed.exitCode)
    }

    @Covers("shell.start", "shell.read", "shell.kill")
    @Test
    fun backgroundJobsLogsAndPathJailedFsEndpoints_workOnRealPythonSidecar() = runBlocking {
        val backend = TermuxHttpSidecarBackend(
            httpClient = client,
            baseUrlProvider = { "http://127.0.0.1:$port" },
            bearerTokenProvider = { token }
        )

        // Start & read finishing job
        val job = backend.startJob("python3 -c 'print(\"job_chunk_ok\")'", tempWorkspace).getOrThrow()
        var output = ""
        var done = false
        repeat(20) {
            val chunk = backend.readJob(job, sinceOffset = output.length).getOrThrow()
            output += chunk.chunk
            done = chunk.done
            if (done) return@repeat
            Thread.sleep(50)
        }
        assertTrue(done)
        assertTrue(output.contains("job_chunk_ok"))

        // Start sleeper job and kill it
        val sleeper = backend.startJob("python3 -c 'import time; time.sleep(30)'", tempWorkspace).getOrThrow()
        assertTrue(backend.killJob(sleeper).getOrThrow())

        // PUT /fs/put, GET /fs/ls, GET /fs/get
        val payload = "line1\nline2".toByteArray()
        val put = backend.writeRemoteFile("sub/report.txt", payload).getOrThrow()
        assertTrue(put.ok)
        assertEquals("sub/report.txt", put.path)

        val entries = backend.listRemoteFiles(".", recursive = true).getOrThrow()
        assertTrue(entries.any { it.path == "sub/report.txt" && it.size == payload.size.toLong() })

        val fetched = backend.readRemoteFile("sub/report.txt").getOrThrow()
        assertEquals("line1\nline2", fetched.bytes.decodeToString())

        // Path traversal must fail with 403
        val escapeRes = backend.readRemoteFile("../etc/passwd")
        assertTrue(escapeRes.isFailure)
        assertTrue(escapeRes.exceptionOrNull()?.message.orEmpty().contains("403"))

        // Symlink escape must fail with 403
        val outsideFile = Files.createTempFile("outside_secret", ".txt").toFile()
        outsideFile.writeText("secret")
        try {
            Files.createSymbolicLink(File(tempWorkspace, "bad_link.txt").toPath(), outsideFile.toPath())
            val symRes = backend.readRemoteFile("bad_link.txt")
            assertTrue(symRes.isFailure)
            assertTrue(symRes.exceptionOrNull()?.message.orEmpty().contains("403"))
        } finally {
            outsideFile.delete()
        }

        // /logs tail returns logged events
        val logs = backend.fetchLogs(20).getOrThrow()
        assertFalse(logs.isEmpty())
    }
}
