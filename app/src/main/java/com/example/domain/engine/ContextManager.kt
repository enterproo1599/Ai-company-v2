package com.example.domain.engine

import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import java.io.File
import java.util.UUID

data class CompactionResult(
    val retainedHistory: List<ChatMessage>,
    val stateBlock: String,
    val compactedMessageCount: Int,
    val offloadedCount: Int,
    val estimatedTokensBefore: Int,
    val estimatedTokensAfter: Int
)

/**
 * Context-window-aware compaction engine (replaces hardcoded `history.size > 6`).
 * - Triggers strictly at >= 70% of the model's real contextWindow.
 * - Offloads large tool results (> ~4,000 tokens / 16,000 chars) to tool-output/<id>.txt with a 20-line stub.
 * - Keeps the last N = 6 messages verbatim and summarizes older turns into a pinned structured state block.
 */
object ContextManager {
    const val COMPACT_THRESHOLD_RATIO = 0.70
    const val OFFLOAD_TOKEN_THRESHOLD = 4_000
    const val VERBATIM_TAIL_MESSAGES = 6
    const val PREVIEW_LINE_COUNT = 20

    fun estimateTokens(messages: List<ChatMessage>): Int =
        messages.sumOf { msg ->
            msg.parts.sumOf { p ->
                when (p) {
                    is Part.Text -> PromptAssembler.approxTokens(p.text)
                    is Part.ToolCall -> PromptAssembler.approxTokens(p.name) + PromptAssembler.approxTokens(p.argumentsJson)
                    is Part.ToolResult -> PromptAssembler.approxTokens(p.content)
                    is Part.File -> PromptAssembler.approxTokens(p.contentOrUri)
                    is Part.Image -> 256
                }
            }
        }

    fun shouldCompact(
        pinnedTokens: Int,
        history: List<ChatMessage>,
        contextWindow: Int
    ): Boolean {
        val safeWindow = contextWindow.coerceAtLeast(4_096)
        val total = pinnedTokens + estimateTokens(history)
        return total >= (safeWindow * COMPACT_THRESHOLD_RATIO).toInt()
    }

    fun compactIfNeeded(
        goal: String,
        acceptanceCriteria: String,
        todoChecklist: String,
        pinnedTokens: Int,
        history: List<ChatMessage>,
        contextWindow: Int,
        workspaceRoot: File? = null,
        projectId: String? = null,
        existingStateBlock: String = ""
    ): CompactionResult {
        val beforeTokens = estimateTokens(history)
        var offloadedCount = 0

        // Step 1: offload oversized tool results (> ~4k tokens) to disk with 20-line preview stub
        val prunedHistory = history.map { msg ->
            val newParts = msg.parts.map { part ->
                if (part is Part.ToolResult && PromptAssembler.approxTokens(part.content) > OFFLOAD_TOKEN_THRESHOLD) {
                    offloadedCount++
                    val savedPath = saveOffload(workspaceRoot, projectId, part.name, part.content)
                    val stub = part.content.lines().take(PREVIEW_LINE_COUNT).joinToString("\n")
                    part.copy(
                        content = "[Tool output offloaded (${part.content.length} chars) to ${savedPath ?: "tool-output"}]\n$stub"
                    )
                } else part
            }
            msg.copy(parts = newParts)
        }

        if (!shouldCompact(pinnedTokens, prunedHistory, contextWindow) || prunedHistory.size <= VERBATIM_TAIL_MESSAGES) {
            return CompactionResult(
                retainedHistory = prunedHistory,
                stateBlock = existingStateBlock,
                compactedMessageCount = 0,
                offloadedCount = offloadedCount,
                estimatedTokensBefore = beforeTokens,
                estimatedTokensAfter = estimateTokens(prunedHistory)
            )
        }

        // Step 2: preserve last N=6 verbatim; fold older turns into structured state block
        val older = prunedHistory.dropLast(VERBATIM_TAIL_MESSAGES)
        val tail = prunedHistory.takeLast(VERBATIM_TAIL_MESSAGES)

        val touchedFiles = mutableSetOf<String>()
        val decisions = mutableListOf<String>()
        val solvedErrors = mutableListOf<String>()
        for (msg in older) {
            msg.parts.forEach { p ->
                when (p) {
                    is Part.ToolCall -> {
                        val fileMatch = Regex(""""(?:path|file_path|filename)"\s*:\s*"([^"]+)"""").find(p.argumentsJson)
                        fileMatch?.groupValues?.get(1)?.let { touchedFiles.add(it) }
                    }
                    is Part.ToolResult -> {
                        if (p.isError) solvedErrors.add("${p.name}: ${p.content.take(120)}")
                    }
                    is Part.Text -> {
                        if (msg.role == MessageRole.ASSISTANT && p.text.isNotBlank()) {
                            decisions.add(p.text.lineSequence().first().take(140))
                        }
                    }
                    else -> Unit
                }
            }
        }

        val stateBlock = buildString {
            appendLine("## Pinned Run State (Compacted ${older.size} earlier message(s))")
            appendLine("- Goal: ${goal.take(240)}")
            if (acceptanceCriteria.isNotBlank()) appendLine("- Criteria: ${acceptanceCriteria.take(240)}")
            if (todoChecklist.isNotBlank()) appendLine("- Todos:\n${todoChecklist.take(400)}")
            if (touchedFiles.isNotEmpty()) appendLine("- Files touched: ${touchedFiles.take(20).joinToString(", ")}")
            if (decisions.isNotEmpty()) appendLine("- Key steps: ${decisions.takeLast(6).joinToString(" | ")}")
            if (solvedErrors.isNotEmpty()) appendLine("- Errors encountered: ${solvedErrors.takeLast(4).joinToString(" | ")}")
        }.trim()

        val newHistory = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text(stateBlock)))) + tail
        return CompactionResult(
            retainedHistory = newHistory,
            stateBlock = stateBlock,
            compactedMessageCount = older.size,
            offloadedCount = offloadedCount,
            estimatedTokensBefore = beforeTokens,
            estimatedTokensAfter = estimateTokens(newHistory)
        )
    }

    private fun saveOffload(workspaceRoot: File?, projectId: String?, toolName: String, content: String): String? {
        val root = workspaceRoot ?: return null
        return runCatching {
            val dir = if (!projectId.isNullOrBlank()) File(root, "projects/$projectId/tool-output") else File(root, "tool-output")
            dir.mkdirs()
            val safe = toolName.replace(Regex("[^a-zA-Z0-9._-]"), "_")
            val file = File(dir, "${safe}_${UUID.randomUUID().toString().take(8)}.txt")
            file.writeText(content)
            file.relativeTo(root).path
        }.getOrNull()
    }
}
