package com.example.domain.engine

import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class ContextEngineV2Test {

    @Test
    fun plantedFacts_40Turns_allFiveAppearInSummariserPromptAndCompactedHistory() = runTest {
        val ws = File.createTempFile("ctx_v2_", "").apply { delete(); mkdirs() }
        try {
            val factPath = "reports/q4_margin_analysis.xlsx"
            val factError = "SQLiteConstraintException: UNIQUE constraint failed: skills.name"
            val factNumber = "42781.55"
            val factPref = "Chairman prefers concise Arabic executive summaries with tables"
            val factDecision = "Chose FTS4 over FTS5 because minSdk 24 lacks guaranteed FTS5"

            val history = mutableListOf<ChatMessage>()
            history.add(ChatMessage(MessageRole.USER, listOf(Part.Text("Note: $factPref"))))
            history.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text("Created $factPath successfully. Decision: $factDecision"))))
            history.add(ChatMessage(MessageRole.USER, listOf(Part.Text("Check total revenue figure $factNumber"))))
            history.add(ChatMessage(MessageRole.TOOL, listOf(Part.ToolResult("err1", "shell.exec", factError, isError = true))))
            for (i in 1..36) {
                history.add(ChatMessage(MessageRole.USER, listOf(Part.Text("Turn $i filler context " + "x".repeat(450)))))
            }

            var capturedPrompt = ""
            val scripted = ContextSummariser { prompt, maxTok, temp ->
                capturedPrompt = prompt
                assertEquals(ContextManager.SUMMARY_MAX_TOKENS, maxTok)
                assertEquals(0.0, temp, 0.001)
                """
                ## Goal and acceptance criteria
                Complete Q4 margin report.
                ## Chairman's instructions and preferences (including corrections)
                $factPref
                ## Progress so far (what is DONE, with file paths and command results)
                Built $factPath with revenue $factNumber.
                ## Key findings (exact error messages, function/API names, numbers, URLs, decisions and the reason for each)
                Error: $factError | Decision: $factDecision | Total: $factNumber
                ## Files created/changed (path — what changed)
                $factPath — created
                ## Open problems and next steps (ordered)
                1. Verify totals.
                """.trimIndent()
            }

            val result = ContextManager.compactWithSummariser(
                goal = "Build Q4 margin report",
                acceptanceCriteria = "All numbers verified",
                todoChecklist = "- [x] analyze",
                pinnedTokens = 500,
                history = history,
                contextWindow = 8_000,
                workspaceRoot = ws,
                projectId = "proj_test",
                summariser = scripted
            )

            assertFalse(result.usedFallback)
            assertTrue(result.compactedMessageCount > 0)
            listOf(factPath, factError, factNumber, factPref, factDecision).forEach { fact ->
                assertTrue("Missing fact in summariser prompt: $fact", capturedPrompt.contains(fact))
                assertTrue("Missing fact in compacted history: $fact", result.retainedHistory.first().parts.filterIsInstance<Part.Text>().first().text.contains(fact))
            }
            val pinnedText = result.retainedHistory.first().parts.filterIsInstance<Part.Text>().first().text
            assertTrue(pinnedText.startsWith("## Run summary (compacted"))
            assertTrue(pinnedText.contains(ContextManager.REORIENTATION_LINE))
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun safeSplitIndex_neverOrphansToolCallAndResultPairs() {
        val history = mutableListOf<ChatMessage>()
        for (i in 1..6) {
            history.add(ChatMessage(MessageRole.USER, listOf(Part.Text("msg $i"))))
        }
        // Index 6: assistant calls tool_pair_1, Index 7: tool returns result for tool_pair_1
        history.add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.ToolCall("tool_pair_1", "file.read", """{"path":"a.kt"}"""))))
        history.add(ChatMessage(MessageRole.TOOL, listOf(Part.ToolResult("tool_pair_1", "file.read", "content a", false))))
        // Remaining 7 messages in tail -> naive keepLast=8 would split right between index 6 and 7!
        for (i in 1..7) {
            history.add(ChatMessage(MessageRole.USER, listOf(Part.Text("tail $i"))))
        }

        val split = ContextManager.safeSplitIndex(history, keepLast = 8)
        assertEquals(6, split)
        val tail = history.subList(split, history.size)
        val tailCallIds = tail.flatMap { it.parts }.filterIsInstance<Part.ToolCall>().map { it.id }.toSet()
        val tailResultCallIds = tail.flatMap { it.parts }.filterIsInstance<Part.ToolResult>().map { it.toolCallId }.toSet()
        assertTrue(tailResultCallIds.all { it in tailCallIds })
    }

    @Test
    fun pruning_onlyTouchesOldToolResults_keepsLast8Verbatim() = runTest {
        val ws = File.createTempFile("ctx_prune_", "").apply { delete(); mkdirs() }
        try {
            val longOutput = (1..80).joinToString("\n") { "line_$it value=ok" }
            val history = buildList {
                add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.ToolCall("old_1", "shell.exec", """{"cmd":"ls"}"""))))
                add(ChatMessage(MessageRole.TOOL, listOf(Part.ToolResult("old_1", "shell.exec", longOutput, false))))
                for (i in 1..6) add(ChatMessage(MessageRole.USER, listOf(Part.Text("spacer $i"))))
                add(ChatMessage(MessageRole.ASSISTANT, listOf(Part.ToolCall("new_1", "shell.exec", """{"cmd":"pwd"}"""))))
                add(ChatMessage(MessageRole.TOOL, listOf(Part.ToolResult("new_1", "shell.exec", longOutput, false))))
            }

            val res = ContextManager.compactWithSummariser(
                goal = "Inspect repo",
                acceptanceCriteria = "",
                todoChecklist = "",
                pinnedTokens = 100,
                history = history,
                contextWindow = 128_000,
                workspaceRoot = ws,
                projectId = "p1",
                summariser = { _, _, _ -> "unused" }
            )

            assertEquals(1, res.prunedToolResultsCount)
            val oldResult = res.retainedHistory[1].parts.first() as Part.ToolResult
            assertTrue(oldResult.content.contains("80 lines"))
            assertTrue(oldResult.content.contains("line_1 value=ok"))
            assertTrue(oldResult.content.contains("line_80 value=ok"))
            assertTrue(oldResult.content.contains("omitted"))

            val recentResult = res.retainedHistory.last().parts.first() as Part.ToolResult
            assertEquals(longOutput, recentResult.content)
        } finally {
            ws.deleteRecursively()
        }
    }

    @Test
    fun summariserFailure_fallsBackToHeuristicCompactor_andLogsViolation() = runTest {
        val history = (1..14).map { i ->
            ChatMessage(MessageRole.ASSISTANT, listOf(Part.Text("Step $i " + "b".repeat(1_600))))
        }
        var recordedViolationReason: String? = null
        val res = ContextManager.compactWithSummariser(
            goal = "Build parser",
            acceptanceCriteria = "Tests pass",
            todoChecklist = "- [~] parse",
            pinnedTokens = 500,
            history = history,
            contextWindow = 6_000,
            summariser = { _, _, _ -> throw RuntimeException("HTTP 503 overloaded") },
            onFallbackViolation = { recordedViolationReason = it }
        )

        assertTrue(res.usedFallback)
        assertNotNull(recordedViolationReason)
        assertTrue(res.stateBlock.contains("Build parser"))
        assertTrue(res.reorientationNote == ContextManager.REORIENTATION_LINE)
    }

    @Test
    fun triggerAt55Percent_usesModelContextWindow() {
        val history = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text("a".repeat(24_000))))) // ~6,000 tokens
        // For 10k window: 6,000 / 10,000 = 60% >= 55% -> SHOULD compact
        assertTrue(ContextManager.shouldCompact(0, history, 10_000))
        // For 20k window: 6,000 / 20,000 = 30% < 55% -> should NOT compact
        assertFalse(ContextManager.shouldCompact(0, history, 20_000))
        // Unknown window falls back to 32k with warning flag
        val (win, warn) = ContextManager.resolveContextWindow(0)
        assertEquals(32_000, win)
        assertTrue(warn)
    }

    @Test
    fun usageReportSlashCommandsAndMeterThresholds_workCleanly() {
        assertEquals("/compress", com.example.domain.usecases.UnifiedSlashCommandRegistry.match("/compress")?.command)
        assertEquals("/usage", com.example.domain.usecases.UnifiedSlashCommandRegistry.match("/usage")?.command)

        val report = ContextManager.formatUsageReport(
            usedTokens = 16_000,
            contextWindow = 32_000,
            cacheHitPercent = 68,
            totalCostUsd = 0.0123,
            compactions = 2
        )
        assertTrue(report.contains("50%"))
        assertTrue(report.contains("68%"))
        assertTrue(report.contains("0.0123"))
        assertTrue(report.contains("Compactions: 2"))

        assertEquals("healthy", com.example.ui.components.ContextMeterColorThresholds.tierName(40))
        assertEquals("warning", com.example.ui.components.ContextMeterColorThresholds.tierName(55))
        assertEquals("critical", com.example.ui.components.ContextMeterColorThresholds.tierName(85))
    }
}
