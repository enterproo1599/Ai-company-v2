package com.example.domain.engine

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class Phase4ContextManagerTest {

    @Test
    fun contextManager_doesNotCompactBelow70Percent_andCompactsAbove70Percent() {
        val shortHistory = (1..10).map {
            ChatMessage(MessageRole.USER, listOf(Part.Text("short message $it")))
        }
        assertFalse(ContextManager.shouldCompact(500, shortHistory, 128_000))
        val unchanged = ContextManager.compactIfNeeded("goal", "criteria", "", 500, shortHistory, 128_000)
        assertEquals(0, unchanged.compactedMessageCount)
        assertEquals(10, unchanged.retainedHistory.size)

        val largeHistory = (1..12).map {
            ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text("step $it " + "A".repeat(4_000))))
        }
        assertTrue(ContextManager.shouldCompact(1_000, largeHistory, 10_000))
        val compacted = ContextManager.compactIfNeeded("Build CSV", "101 lines", "- [~] write", 1_000, largeHistory, 10_000)
        assertTrue(compacted.compactedMessageCount > 0)
        assertEquals(ContextManager.VERBATIM_TAIL_MESSAGES + 1, compacted.retainedHistory.size)
        assertTrue(compacted.stateBlock.contains("Build CSV"))
    }

    @Test
    fun contextManager_offloadsOversizedToolResultsToDiskWithPreviewStub() {
        val ctx = ApplicationProvider.getApplicationContext<Context>()
        val ws = File(ctx.cacheDir, "ctx_offload_${System.nanoTime()}").apply { mkdirs() }
        try {
            val hugeBody = (1..2_000).joinToString("\n") { "row_$it payload_" + "z".repeat(12) }
            val history = listOf(
                ChatMessage(MessageRole.TOOL, listOf(Part.ToolResult("c1", "file.read", hugeBody, false)))
            )
            val result = ContextManager.compactIfNeeded(
                goal = "Read log", acceptanceCriteria = "", todoChecklist = "",
                pinnedTokens = 100, history = history, contextWindow = 128_000,
                workspaceRoot = ws, projectId = "p_ctx"
            )
            assertEquals(1, result.offloadedCount)
            val part = result.retainedHistory.first().parts.first() as Part.ToolResult
            assertTrue(part.content.contains("Tool output offloaded"))
            assertTrue(part.content.contains("row_1 "))
            assertTrue(File(ws, "projects/p_ctx/tool-output").listFiles()?.isNotEmpty() == true)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun promptSectionBudgets_scaleWithContextWindow() {
        val small = PromptSectionBudgets.scaledForContextWindow(16_000)
        val large = PromptSectionBudgets.scaledForContextWindow(200_000)
        assertTrue(large.handbookMaxTokens > small.handbookMaxTokens)
        assertTrue(large.dependencyOutputsMaxTokens > small.dependencyOutputsMaxTokens)
        assertTrue(large.reserveOutputTokens > small.reserveOutputTokens)
    }
}
