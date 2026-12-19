package com.example.domain.engine

import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part

/**
 * Legacy regex/heuristic compaction block kept strictly as the fallback chain
 * when the LLM summariser fails, times out, or Low-cost mode is enabled (Phase C2).
 */
object HeuristicCompactor {
    fun buildStateBlock(
        goal: String,
        acceptanceCriteria: String,
        todoChecklist: String,
        olderMessages: List<ChatMessage>,
        existingStateBlock: String = ""
    ): String {
        val touchedFiles = linkedSetOf<String>()
        val decisions = mutableListOf<String>()
        val solvedErrors = mutableListOf<String>()
        val keyNumbers = mutableListOf<String>()

        for (msg in olderMessages) {
            msg.parts.forEach { p ->
                when (p) {
                    is Part.ToolCall -> {
                        val fileMatch = Regex(""""(?:path|file_path|filename)"\s*:\s*"([^"]+)"""").find(p.argumentsJson)
                        fileMatch?.groupValues?.get(1)?.let { touchedFiles.add(it) }
                    }
                    is Part.ToolResult -> {
                        if (p.isError) solvedErrors.add("${p.name}: ${p.content.take(160)}")
                    }
                    is Part.Text -> {
                        if (msg.role == MessageRole.ASSISTANT && p.text.isNotBlank()) {
                            decisions.add(p.text.lineSequence().first().take(160))
                        }
                    }
                    else -> Unit
                }
            }
        }

        return buildString {
            appendLine("## Pinned Run State (Compacted ${olderMessages.size} earlier message(s))")
            appendLine("- Goal: ${goal.take(240)}")
            if (acceptanceCriteria.isNotBlank()) appendLine("- Criteria: ${acceptanceCriteria.take(240)}")
            if (todoChecklist.isNotBlank()) appendLine("- Todos:\n${todoChecklist.take(400)}")
            if (existingStateBlock.isNotBlank()) {
                val priorLine = existingStateBlock.lines()
                    .filterNot { it.startsWith("## ") }
                    .take(8)
                    .joinToString("\n")
                if (priorLine.isNotBlank()) appendLine("- Prior state:\n$priorLine")
            }
            if (touchedFiles.isNotEmpty()) appendLine("- Files touched: ${touchedFiles.take(20).joinToString(", ")}")
            if (decisions.isNotEmpty()) appendLine("- Key steps: ${decisions.takeLast(6).joinToString(" | ")}")
            if (solvedErrors.isNotEmpty()) appendLine("- Errors encountered: ${solvedErrors.takeLast(4).joinToString(" | ")}")
            if (keyNumbers.isNotEmpty()) appendLine("- Key numbers: ${keyNumbers.takeLast(4).joinToString(" | ")}")
        }.trim()
    }
}
