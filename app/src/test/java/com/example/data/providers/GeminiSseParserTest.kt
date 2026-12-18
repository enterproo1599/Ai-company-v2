package com.example.data.providers

import com.example.domain.models.StreamEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiSseParserTest {

    @Test
    fun textStreaming_usageMetadata_andThoughtsFiltered() {
        val parser = GeminiSseParser(
            estimatedInputChars = 80,
            inputPricePer1M = 0.075,
            outputPricePer1M = 0.30
        )

        val events = mutableListOf<StreamEvent>()
        events += parser.onEventData(
            """{"candidates":[{"content":{"parts":[{"text":"Internal thinking","thought":true},{"text":"Hello "}]}}],"usageMetadata":{"promptTokenCount":40,"candidatesTokenCount":3,"totalTokenCount":43}}"""
        )
        events += parser.onEventData(
            """{"candidates":[{"content":{"parts":[{"text":"from Gemini"}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":40,"candidatesTokenCount":10,"totalTokenCount":50}}"""
        )
        events += parser.onStreamClosed()

        assertEquals(
            "Hello from Gemini",
            events.filterIsInstance<StreamEvent.TextDelta>().joinToString("") { it.text }
        )

        val usage = events.filterIsInstance<StreamEvent.Usage>().single()
        assertFalse(usage.estimated)
        assertEquals(40, usage.inTokens)
        assertEquals(10, usage.outTokens)
        assertEquals("STOP", events.filterIsInstance<StreamEvent.Done>().single().finishReason)
    }

    @Test
    fun functionCallParts_emittedAsUnifiedToolCalls() {
        val parser = GeminiSseParser(50, 0.0, 0.0)
        val events = mutableListOf<StreamEvent>()

        events += parser.onEventData(
            """{"candidates":[{"content":{"parts":[{"functionCall":{"name":"read_url","args":{"url":"https://example.com"}}}]},"finishReason":"STOP"}],"usageMetadata":{"promptTokenCount":25,"candidatesTokenCount":9}}"""
        )
        events += parser.onStreamClosed()

        val tc = events.filterIsInstance<StreamEvent.ToolCall>().single()
        assertEquals("read_url", tc.name)
        assertEquals("""{"url":"https://example.com"}""", tc.argumentsJson)
        assertEquals("STOP", events.filterIsInstance<StreamEvent.Done>().single().finishReason)
    }

    @Test
    fun errorPayload_andTruncatedStream_handledCleanly() {
        val errParser = GeminiSseParser(20, 0.0, 0.0)
        val errEvents = errParser.onEventData(
            """{"error":{"code":403,"message":"API key not valid","status":"PERMISSION_DENIED"}}"""
        )
        assertEquals("API key not valid", errEvents.filterIsInstance<StreamEvent.Error>().single().message)

        val truncParser = GeminiSseParser(20, 0.0, 0.0)
        val truncEvents = mutableListOf<StreamEvent>()
        truncEvents += truncParser.onEventData("""{"candidates":[{"content":{"parts":[{"text":"Half reply"}]}}]}""")
        truncEvents += truncParser.onStreamClosed()

        assertTrue(truncEvents.any { it is StreamEvent.Usage && it.estimated })
        val truncErr = truncEvents.filterIsInstance<StreamEvent.Error>().single()
        assertTrue(truncErr.retryable)
        assertTrue(truncErr.message.contains("truncated", ignoreCase = true))
    }
}
