package com.example.domain.engine

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files

class TraceRecorderTest {

    private lateinit var tempDir: File
    private lateinit var recorder: TraceRecorder

    @Before
    fun setup() {
        tempDir = Files.createTempDirectory("trace_rec_test").toFile()
        recorder = TraceRecorder(tempDir)
    }

    @After
    fun tearDown() {
        tempDir.deleteRecursively()
    }

    @Test
    fun appendStep_redactsSecretsAndOffloadsLargeOutputs() {
        val secretKey = "sk-proj-1234567890abcdef1234567890abcdef"
        val bigOutput = ("LINE_DATA_OK_" + "x".repeat(40) + "\n").repeat(120) + "secret=$secretKey"

        val file = recorder.appendStep(
            "run_alpha/1",
            TraceStepEntry(
                t = 1_000L,
                step = 1,
                role = "assistant",
                text = "Using token $secretKey",
                toolCalls = listOf(TraceToolCall("c1", "shell.exec", """{"cmd":"echo $secretKey"}""")),
                toolResults = listOf(TraceToolResult("c1", "shell.exec", true, bigOutput, null, 42L)),
                hookVerdicts = listOf("ok $secretKey"),
                toolsSentCount = 12,
                toolsSentNames = listOf("file.read", "shell.exec"),
                usage = TraceUsage(inTokens = 500, outTokens = 120, cacheReadTokens = 300, cacheWriteTokens = 50, costUsd = 0.002),
                ms = 110L
            )
        )
        assertNotNull(file)
        assertTrue(file!!.exists())

        val rawJsonl = file.readText()
        assertFalse("Secret leaked into JSONL trace!", rawJsonl.contains(secretKey))
        assertTrue("Expected REDACTED marker", rawJsonl.contains("REDACTED"))

        val entries = recorder.readTrace("run_alpha/1")
        assertEquals(1, entries.size)
        val entry = entries.single()
        assertEquals(12, entry.toolsSentCount)
        assertEquals(300, entry.usage.cacheReadTokens)

        val offloadedName = entry.toolResults.single().offloadedPath
        assertNotNull("Expected large (>4000 chars) tool output to be offloaded", offloadedName)
        val offloadedFile = File(file.parentFile, offloadedName!!)
        assertTrue("Offloaded file missing on disk", offloadedFile.exists())
        assertFalse("Secret leaked into offloaded file!", offloadedFile.readText().contains(secretKey))
    }

    @Test
    fun buildDebugBundle_sanitizesSensitiveSettingsAndListsRuns() {
        recorder.appendStep(
            "run_b1",
            TraceStepEntry(
                t = 2_000L,
                step = 1,
                role = "assistant",
                text = "Done",
                usage = TraceUsage(inTokens = 200, outTokens = 80, cacheReadTokens = 150, costUsd = 0.001)
            )
        )

        val ids = recorder.listRunIds()
        assertEquals(listOf("run_b1"), ids)

        val bundle = recorder.buildDebugBundle(
            "run_b1",
            mapOf(
                "safety_policy_mode" to "AUTO",
                "openai_api_key" to "sk-super-secret-value-999999999999",
                "auth_token" to "tok_secret_value",
                "enc_key_alias" to "encrypted_blob",
                "max_steps" to "40"
            )
        )
        assertTrue(bundle.contains("safety_policy_mode=AUTO"))
        assertTrue(bundle.contains("max_steps=40"))
        assertTrue(bundle.contains("cacheReadTokens: 150"))
        assertFalse(bundle.contains("sk-super-secret"))
        assertFalse(bundle.contains("tok_secret_value"))
        assertFalse(bundle.contains("encrypted_blob"))
    }
}
