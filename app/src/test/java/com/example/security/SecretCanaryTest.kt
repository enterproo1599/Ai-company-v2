package com.example.security

import com.example.data.security.RedactingHttpLogger
import com.example.domain.engine.HookEngine
import com.example.domain.engine.TraceRecorder
import com.example.domain.engine.TraceStepEntry
import com.example.domain.engine.TraceToolCall
import com.example.domain.engine.TraceToolResult
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SecretCanaryTest {

    @Test
    fun canarySecretsNeverAppearInTracesDebugBundleOrHttpLogs() {
        val canaryOpenAi = "sk-proj-CANARY9876543210ABCDEF"
        val canaryGemini = "AIzaSyCANARY1234567890abcdefg"
        val canaryBearer = "Bearer CANARY_SUPER_SECRET_TOKEN_123"
        val ws = java.nio.file.Files.createTempDirectory("canary_trace_ws").toFile()
        try {
            val recorder = TraceRecorder(ws)
            recorder.appendStep(
                runId = "run_canary",
                entry = TraceStepEntry(
                    t = 1L,
                    step = 1,
                    role = "assistant",
                    text = "Using $canaryOpenAi and $canaryGemini with $canaryBearer",
                    toolCalls = listOf(TraceToolCall("c1", "http.fetch", "header=$canaryBearer")),
                    toolResults = listOf(TraceToolResult("c1", "http.fetch", true, "leak=$canaryOpenAi"))
                )
            )
            val traceText = recorder.traceFile("run_canary")!!.readText()
            assertFalse("OpenAI canary leaked in trace", traceText.contains(canaryOpenAi))
            assertFalse("Gemini canary leaked in trace", traceText.contains(canaryGemini))
            assertFalse("Bearer canary leaked in trace", traceText.contains("CANARY_SUPER_SECRET_TOKEN_123"))

            val bundle = recorder.buildDebugBundle(
                runId = "run_canary",
                settingsSnapshot = mapOf(
                    "enc_openai_key" to canaryOpenAi,
                    "telegram_token" to canaryBearer,
                    "ui_language" to "ar"
                )
            )
            assertFalse(bundle.contains(canaryOpenAi))
            assertFalse(bundle.contains(canaryGemini))
            assertFalse(bundle.contains("CANARY_SUPER_SECRET_TOKEN_123"))
            assertTrue(bundle.contains("ui_language=ar"))

            val httpSanitized = RedactingHttpLogger.sanitize("Auth: $canaryBearer key=$canaryOpenAi gem=$canaryGemini")
            assertFalse(httpSanitized.contains(canaryOpenAi))
            assertFalse(httpSanitized.contains(canaryGemini))
            assertFalse(httpSanitized.contains("CANARY_SUPER_SECRET_TOKEN_123"))

            val hookSanitized = HookEngine.redactSecrets("token=$canaryOpenAi")
            assertFalse(hookSanitized.contains(canaryOpenAi))
        } finally {
            ws.deleteRecursively()
        }
    }
}
