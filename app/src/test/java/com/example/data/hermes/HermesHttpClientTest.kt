package com.example.data.hermes

import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.net.InetSocketAddress
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger

class HermesHttpClientTest {

    private lateinit var server: HttpServer
    private var baseUrl: String = ""

    private val authHeaders = CopyOnWriteArrayList<String>()
    private val lastEventIds = CopyOnWriteArrayList<String>()
    private val eventRequestCount = AtomicInteger(0)

    @Volatile
    private var forceCapStatus: Int = 200

    @Volatile
    private var forceDisconnectOnceOnRunEvents: Boolean = false

    @Volatile
    private var stopCalledRunId: String? = null

    private fun readFixture(name: String): String =
        javaClass.classLoader!!.getResourceAsStream("hermes/$name")!!
            .bufferedReader()
            .use { it.readText() }

    @Before
    fun startServer() {
        server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/v1/capabilities") { ex ->
            ex.requestHeaders.getFirst("Authorization")?.let { authHeaders.add(it) }
            if (forceCapStatus != 200) {
                val msg = """{"error":"HTTP $forceCapStatus"}"""
                val bytes = msg.toByteArray()
                ex.sendResponseHeaders(forceCapStatus, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
                return@createContext
            }
            val bytes = readFixture("capabilities.json").toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/v1/chat/completions") { ex ->
            ex.requestHeaders.getFirst("Authorization")?.let { authHeaders.add(it) }
            ex.requestBody.readBytes()
            val bytes = readFixture("chat_stream.sse").toByteArray()
            ex.responseHeaders.add("Content-Type", "text/event-stream")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.createContext("/v1/runs") { ex ->
            ex.requestHeaders.getFirst("Authorization")?.let { authHeaders.add(it) }
            val path = ex.requestURI.path
            when {
                path == "/v1/runs" && ex.requestMethod == "POST" -> {
                    ex.requestBody.readBytes()
                    val bytes = readFixture("run_start.json").toByteArray()
                    ex.responseHeaders.add("Content-Type", "application/json")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                path.endsWith("/events") -> {
                    val attempt = eventRequestCount.incrementAndGet()
                    ex.requestHeaders.getFirst("Last-Event-ID")?.let { lastEventIds.add(it) }
                    val allFrames = readFixture("run_events.sse").split("\n\n").filter { it.isNotBlank() }
                    val payload = if (forceDisconnectOnceOnRunEvents && attempt == 1) {
                        allFrames.take(2).joinToString("\n\n") + "\n\n"
                    } else if (ex.requestHeaders.getFirst("Last-Event-ID") == "evt_2") {
                        allFrames.drop(2).joinToString("\n\n") + "\n\n"
                    } else {
                        allFrames.joinToString("\n\n") + "\n\n"
                    }
                    val bytes = payload.toByteArray()
                    ex.responseHeaders.add("Content-Type", "text/event-stream")
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                path.endsWith("/stop") -> {
                    stopCalledRunId = path.removePrefix("/v1/runs/").removeSuffix("/stop")
                    val bytes = """{"ok":true}""".toByteArray()
                    ex.sendResponseHeaders(200, bytes.size.toLong())
                    ex.responseBody.use { it.write(bytes) }
                }
                else -> {
                    ex.sendResponseHeaders(404, 0)
                    ex.responseBody.close()
                }
            }
        }
        server.createContext("/v1/jobs") { ex ->
            val bytes = readFixture("jobs.json").toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        baseUrl = "http://127.0.0.1:${server.address.port}"
    }

    @After
    fun stopServer() {
        server.stop(0)
    }

    @Test
    fun capabilitiesAndChatStream_parseFixturesAndVerifyBearerAuth() = runBlocking {
        val client = HermesHttpClient(
            baseHttpClient = OkHttpClient(),
            baseUrlProvider = { baseUrl },
            apiKeyProvider = { "hermes-secret-xyz" }
        )

        val caps = client.capabilities().getOrThrow()
        assertEquals("0.4.2", caps.version)
        assertTrue(caps.supportsRuns)
        assertTrue(caps.supportsJobs)
        assertTrue(caps.supportsToolProgress)
        assertTrue(caps.supportsApprovals)

        val chunks = client.chat(
            messages = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("Check README")))),
            sessionId = "sess_1",
            stream = true
        ).toList()

        assertTrue(chunks.any { it is HermesChunk.ToolProgress && it.tool == "read_file" && it.status == "started" })
        assertTrue(chunks.any { it is HermesChunk.ToolProgress && it.tool == "read_file" && it.status == "completed" })
        val fullText = chunks.filterIsInstance<HermesChunk.TextDelta>().joinToString("") { it.text }
        assertEquals("Hermes checked README.md cleanly.", fullText)
        assertTrue(chunks.any { it is HermesChunk.Usage && it.inTokens == 120 && it.outTokens == 18 })
        assertTrue(chunks.any { it is HermesChunk.Done })
        assertTrue(authHeaders.all { it == "Bearer hermes-secret-xyz" })
    }

    @Test
    fun runEvents_reconnectsWithLastEventIdAfterDrop_andHandlesErrors() = runBlocking {
        forceDisconnectOnceOnRunEvents = true
        val client = HermesHttpClient(
            baseHttpClient = OkHttpClient(),
            baseUrlProvider = { baseUrl },
            apiKeyProvider = { "top-secret-token-999" },
            sseHeartbeatTimeoutMs = 5_000L,
            reconnectBackoffMs = 30L,
            maxSseReconnects = 3
        )

        val handle = client.startRun("Run pytest", "sess_emp_dev_proj1", "Keep it concise").getOrThrow()
        assertEquals("hrun_01JFAKE9X", handle.runId)

        val events = client.runEvents(handle.runId).toList()
        assertTrue("Expected reconnect to send Last-Event-ID=evt_2", lastEventIds.contains("evt_2"))
        assertTrue(events.any { it is HermesEvent.Started })
        assertTrue(events.any { it is HermesEvent.ToolProgress && it.status == "completed" && it.output.contains("3 passed") })
        assertTrue(events.any { it is HermesEvent.Completed && it.inTokens == 240 })

        client.stopRun(handle.runId).getOrThrow()
        assertEquals("hrun_01JFAKE9X", stopCalledRunId)

        val jobs = client.listJobs().getOrThrow()
        assertEquals(1, jobs.size)
        assertEquals("Daily Repo Digest", jobs.first().name)

        // Error mapping: 401 & 429 must map cleanly without exposing token
        forceCapStatus = 401
        val unauth = client.capabilities().exceptionOrNull() as HermesApiException
        assertEquals(HermesErrorKind.UNAUTHORIZED, unauth.kind)
        assertFalse(unauth.message.orEmpty().contains("top-secret-token-999"))

        forceCapStatus = 429
        val rate = client.capabilities().exceptionOrNull() as HermesApiException
        assertEquals(HermesErrorKind.RATE_LIMITED, rate.kind)

        // TLS guard: public cleartext http:// must be blocked before any network call
        val publicCleartext = HermesHttpClient(
            baseHttpClient = OkHttpClient(),
            baseUrlProvider = { "http://hermes.public-example.org:8642" }
        )
        val blocked = publicCleartext.capabilities().exceptionOrNull() as HermesApiException
        assertEquals(HermesErrorKind.TLS_BLOCKED, blocked.kind)
    }
}
