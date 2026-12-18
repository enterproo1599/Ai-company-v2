package com.example.data.providers

import com.example.domain.models.StreamEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenAiCompatSseParserTest {

    @Test
    fun textStreaming_andExplicitUsage_parsedAccurately() {
        val parser = OpenAiCompatSseParser(
            estimatedInputChars = 40,
            inputPricePer1M = 1.0,
            outputPricePer1M = 2.0
        )

        val events = mutableListOf<StreamEvent>()
        events += parser.onEventData("""{"choices":[{"index":0,"delta":{"content":"Hello "}}]}""")
        events += parser.onEventData("""{"choices":[{"index":0,"delta":{"content":"world"},"finish_reason":"stop"}]}""")
        events += parser.onEventData("""{"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":5}}""")
        events += parser.onEventData("[DONE]")
        events += parser.onStreamClosed()

        val text = events.filterIsInstance<StreamEvent.TextDelta>().joinToString("") { it.text }
        assertEquals("Hello world", text)

        val usage = events.filterIsInstance<StreamEvent.Usage>().single()
        assertEquals(10, usage.inTokens)
        assertEquals(5, usage.outTokens)
        assertFalse(usage.estimated)
        assertEquals(0.00002, usage.costUsd, 1e-9)

        val done = events.filterIsInstance<StreamEvent.Done>().single()
        assertEquals("stop", done.finishReason)
    }

    @Test
    fun indexedToolCalls_accumulateArgumentsAcrossChunks() {
        val parser = OpenAiCompatSseParser(100, 0.0, 0.0)
        val events = mutableListOf<StreamEvent>()

        events += parser.onEventData(
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"call_abc","type":"function","function":{"name":"web_search","arguments":"{\"query\":"}}]}}]}"""
        )
        events += parser.onEventData(
            """{"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"arguments":"\"AI Company\"}"}}]},"finish_reason":"tool_calls"}]}"""
        )
        events += parser.onEventData("[DONE]")

        val toolCalls = events.filterIsInstance<StreamEvent.ToolCall>()
        assertEquals(1, toolCalls.size)
        assertEquals("call_abc", toolCalls[0].id)
        assertEquals("web_search", toolCalls[0].name)
        assertEquals("""{"query":"AI Company"}""", toolCalls[0].argumentsJson)
    }

    @Test
    fun missingUsage_triggersTokenEstimation() {
        val parser = OpenAiCompatSseParser(
            estimatedInputChars = 80,
            inputPricePer1M = 0.5,
            outputPricePer1M = 1.5
        )
        val events = mutableListOf<StreamEvent>()
        events += parser.onEventData("""{"choices":[{"index":0,"delta":{"content":"Local model reply"},"finish_reason":"stop"}]}""")
        events += parser.onEventData("[DONE]")

        val usage = events.filterIsInstance<StreamEvent.Usage>().single()
        assertTrue(usage.estimated)
        assertEquals(20, usage.inTokens)
        assertEquals(5, usage.outTokens)
    }

    @Test
    fun errorPayload_emitsStreamError() {
        val parser = OpenAiCompatSseParser(20, 0.0, 0.0)
        val events = parser.onEventData("""{"error":{"message":"Invalid API key provided","type":"invalid_request_error"}}""")

        val err = events.filterIsInstance<StreamEvent.Error>().single()
        assertEquals("Invalid API key provided", err.message)
    }

    @Test
    fun truncatedStream_emitsTruncatedErrorAndEstimatedUsage() {
        val parser = OpenAiCompatSseParser(40, 0.0, 0.0)
        val events = mutableListOf<StreamEvent>()
        events += parser.onEventData("""{"choices":[{"index":0,"delta":{"content":"Partial..."}}]}""")
        events += parser.onStreamClosed()

        assertTrue(events.any { it is StreamEvent.Usage && it.estimated })
        val err = events.filterIsInstance<StreamEvent.Error>().single()
        assertTrue(err.retryable)
        assertTrue(err.message.contains("truncated", ignoreCase = true))
    }
}
