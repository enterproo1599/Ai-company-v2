package com.example.data.providers

import com.example.domain.models.StreamEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnthropicSseParserTest {

    @Test
    fun textStreaming_andTokenUsage_parsedFromRecordedFixture() {
        val parser = AnthropicSseParser(
            estimatedInputChars = 100,
            inputPricePer1M = 3.0,
            outputPricePer1M = 15.0
        )

        val events = mutableListOf<StreamEvent>()
        events += parser.onEvent(
            "message_start",
            """{"type":"message_start","message":{"id":"msg_1","role":"assistant","usage":{"input_tokens":50,"output_tokens":1}}}"""
        )
        events += parser.onEvent(
            "content_block_start",
            """{"type":"content_block_start","index":0,"content_block":{"type":"text","text":""}}"""
        )
        events += parser.onEvent("ping", """{"type":"ping"}""")
        events += parser.onEvent(
            "content_block_delta",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Marhaba "}}"""
        )
        events += parser.onEvent(
            "content_block_delta",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Chairman"}}"""
        )
        events += parser.onEvent("content_block_stop", """{"type":"content_block_stop","index":0}""")
        events += parser.onEvent(
            "message_delta",
            """{"type":"message_delta","delta":{"stop_reason":"end_turn"},"usage":{"output_tokens":12}}"""
        )
        events += parser.onEvent("message_stop", """{"type":"message_stop"}""")
        events += parser.onStreamClosed()

        assertEquals(
            "Marhaba Chairman",
            events.filterIsInstance<StreamEvent.TextDelta>().joinToString("") { it.text }
        )

        val usage = events.filterIsInstance<StreamEvent.Usage>().single()
        assertFalse(usage.estimated)
        assertEquals(50, usage.inTokens)
        assertEquals(12, usage.outTokens)
        val expectedCost = (50 / 1_000_000.0) * 3.0 + (12 / 1_000_000.0) * 15.0
        assertEquals(expectedCost, usage.costUsd, 1e-9)

        assertEquals("end_turn", events.filterIsInstance<StreamEvent.Done>().single().finishReason)
    }

    @Test
    fun toolUseBlocks_accumulatePartialJsonAndFlushOnBlockStop() {
        val parser = AnthropicSseParser(40, 0.0, 0.0)
        val events = mutableListOf<StreamEvent>()

        events += parser.onEvent(
            "message_start",
            """{"type":"message_start","message":{"usage":{"input_tokens":30}}}"""
        )
        events += parser.onEvent(
            "content_block_start",
            """{"type":"content_block_start","index":0,"content_block":{"type":"tool_use","id":"toolu_01ABC","name":"calc_eval","input":{}}}"""
        )
        events += parser.onEvent(
            "content_block_delta",
            """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"{\"expr\":\"2+2\""}}"""
        )
        events += parser.onEvent(
            "content_block_delta",
            """{"type":"content_block_delta","index":0,"delta":{"type":"input_json_delta","partial_json":"}"}}"""
        )
        events += parser.onEvent("content_block_stop", """{"type":"content_block_stop","index":0}""")
        events += parser.onEvent(
            "message_delta",
            """{"type":"message_delta","delta":{"stop_reason":"tool_use"},"usage":{"output_tokens":18}}"""
        )
        events += parser.onEvent("message_stop", """{"type":"message_stop"}""")

        val toolCall = events.filterIsInstance<StreamEvent.ToolCall>().single()
        assertEquals("toolu_01ABC", toolCall.id)
        assertEquals("calc_eval", toolCall.name)
        assertEquals("""{"expr":"2+2"}""", toolCall.argumentsJson)
        assertEquals("tool_use", events.filterIsInstance<StreamEvent.Done>().single().finishReason)
    }

    @Test
    fun errorEvent_andTruncatedStream_handledCleanly() {
        val errParser = AnthropicSseParser(40, 0.0, 0.0)
        val errEvents = errParser.onEvent(
            "error",
            """{"type":"error","error":{"type":"overloaded_error","message":"Overloaded"}}"""
        )
        val err = errEvents.filterIsInstance<StreamEvent.Error>().single()
        assertEquals("Overloaded", err.message)
        assertTrue(err.retryable)

        val truncParser = AnthropicSseParser(40, 0.0, 0.0)
        val truncEvents = mutableListOf<StreamEvent>()
        truncEvents += truncParser.onEvent(
            "content_block_delta",
            """{"type":"content_block_delta","index":0,"delta":{"type":"text_delta","text":"Partial"}}"""
        )
        truncEvents += truncParser.onStreamClosed()

        val truncErr = truncEvents.filterIsInstance<StreamEvent.Error>().single()
        assertTrue(truncErr.retryable)
        assertTrue(truncErr.message.contains("truncated", ignoreCase = true))
    }
}
