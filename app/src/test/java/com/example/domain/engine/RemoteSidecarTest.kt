package com.example.domain.engine

import android.content.Context
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.example.data.room.AppDatabase
import com.example.data.tools.WorkspaceManager
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.After
import org.junit.Assert.assertEquals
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
class RemoteSidecarTest {

    private lateinit var db: AppDatabase
    private lateinit var localWorkspaceRoot: File
    private lateinit var remoteWorkspaceDir: File
    private var serverProcess: Process? = null
    private var port: Int = 0
    private val token = "remote_bearer_token_test"
    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(5, TimeUnit.SECONDS)
        .readTimeout(10, TimeUnit.SECONDS)
        .build()

    @Before
    fun setUp() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        db = Room.inMemoryDatabaseBuilder(ctx, AppDatabase::class.java)
            .allowMainThreadQueries()
            .setQueryExecutor { it.run() }
            .setTransactionExecutor { it.run() }
            .build()
        localWorkspaceRoot = Files.createTempDirectory("remote_local_ws").toFile()
        remoteWorkspaceDir = Files.createTempDirectory("remote_sidecar_ws").toFile()
        port = ServerSocket(0).use { it.localPort }

        val script = File("src/main/assets/termux_agent_server.py").takeIf { it.exists() }
            ?: File("app/src/main/assets/termux_agent_server.py")
        val pb = ProcessBuilder("python3", script.absolutePath)
        val logFile = Files.createTempFile("remote_sidecar_log", ".log").toFile().apply { deleteOnExit() }
        pb.environment()["AI_COMPANY_HOST"] = "127.0.0.1"
        pb.environment()["AI_COMPANY_PORT"] = port.toString()
        pb.environment()["AI_COMPANY_TOKEN"] = token
        pb.environment()["AI_COMPANY_WORKSPACE"] = remoteWorkspaceDir.absolutePath
        pb.environment()["AI_COMPANY_LOG"] = logFile.absolutePath
        serverProcess = pb.start()
    }

    @After
    fun tearDown() {
        serverProcess?.destroyForcibly()
        serverProcess?.waitFor(2, TimeUnit.SECONDS)
        db.close()
        localWorkspaceRoot.deleteRecursively()
        remoteWorkspaceDir.deleteRecursively()
    }

    @Test
    fun remoteSidecar_blocksPublicCleartext_allowsLocal_andMirrorsWorkspaceOutputs() = runBlocking {
        // 1. Public cleartext HTTP must be blocked before network call
        val publicHttp = RemoteSidecarBackend(
            httpClient = httpClient,
            baseUrlProvider = { "http://runner.example.com:8643" },
            bearerTokenProvider = { token }
        )
        val blocked = publicHttp.healthCheck()
        assertTrue(blocked.isFailure)
        assertTrue(blocked.exceptionOrNull()?.message.orEmpty().contains("HTTPS required", ignoreCase = true))

        // 2. Localhost HTTP remote sidecar connects and mirrors files to local WorkspaceManager
        val remote = RemoteSidecarBackend(
            httpClient = httpClient,
            baseUrlProvider = { "http://127.0.0.1:$port" },
            bearerTokenProvider = { token }
        )
        var healthy = false
        repeat(30) {
            if (remote.healthCheck().isSuccess) {
                healthy = true
                return@repeat
            }
            Thread.sleep(100)
        }
        assertTrue(healthy)

        remote.writeRemoteFile("deliverables/output.txt", "remote artifact text".toByteArray()).getOrThrow()

        val router = ExecutionBackendRouter(
            sidecar = null,
            pendingIntentBackend = null,
            sandbox = InternalSandboxBackend(localWorkspaceRoot),
            remoteSidecar = remote,
            projectModeProvider = { RuntimeBackendMode.REMOTE_RUNNER }
        )
        val mgr = RuntimeManager(router, db.v6Dao(), db.storageDao(), localWorkspaceRoot)
        val wsMgr = WorkspaceManager(localWorkspaceRoot, db)
        val pulledCount = mgr.mirrorRemoteOutputsToLocal("proj_remote", wsMgr)
        assertEquals(1, pulledCount)

        val localText = wsMgr.readFileText("proj_remote", "deliverables/output.txt").getOrThrow()
        assertEquals("remote artifact text", localText)
    }
}
