package com.example.release

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.domain.engine.TraceRecorder
import com.example.domain.engine.TraceStepEntry
import com.example.domain.usecases.NlScheduleProposal
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ReleaseSmokeTest {

    @Test
    fun loadsBundledAssetsAndSerializesRunModels() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val sidecar = ctx.assets.open("termux_agent_server.py").bufferedReader().use { it.readText() }
        assertTrue(sidecar.contains("/mcp/spawn"))
        assertTrue(sidecar.contains("shell=False"))

        val parity = ctx.assets.open("tool_parity.json").bufferedReader().use { it.readText() }
        assertTrue(parity.contains("\"entries\""))

        val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }
        val step = TraceStepEntry(t = 100L, step = 1, role = "assistant", text = "ok")
        val decodedStep = json.decodeFromString<TraceStepEntry>(json.encodeToString(step))
        assertEquals(step, decodedStep)

        val prop = NlScheduleProposal(
            title = "Digest",
            prompt = "News",
            cronExpression = "0 9 * * 1-5",
            scheduleKind = "DAILY",
            intervalHours = 24,
            deliveryTarget = "IN_APP",
            humanSummary = "Weekdays at 09:00"
        )
        val decodedProp = json.decodeFromString<NlScheduleProposal>(json.encodeToString(prop))
        assertEquals(prop, decodedProp)
    }

    @Test
    fun traceRecorderRotatesToKeepLast50Runs() {
        val ws = java.nio.file.Files.createTempDirectory("rotate_trace_ws").toFile()
        try {
            val recorder = TraceRecorder(ws)
            for (i in 1..58) {
                val f = recorder.appendStep("run_$i", TraceStepEntry(t = i.toLong(), step = 1, role = "assistant", text = "s$i"))
                f?.parentFile?.setLastModified(1_000_000L + i * 1_000L)
            }
            val remaining = File(ws, ".runs").listFiles()?.count { it.isDirectory } ?: 0
            assertTrue("Expected <= 50 trace dirs, got $remaining", remaining <= 50)
            assertEquals(50, recorder.listRunIds(limit = 100).size)
        } finally {
            ws.deleteRecursively()
        }
    }
}
