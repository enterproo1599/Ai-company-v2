package com.example.domain.engine

import com.example.domain.models.ChatMessage
import com.example.domain.models.MessageRole
import com.example.domain.models.Part
import kotlinx.coroutines.withTimeoutOrNull
import java.io.File
import java.util.UUID

data class CompactionResult(
    val retainedHistory: List<ChatMessage>,
    val stateBlock: String,
    val compactedMessageCount: Int,
    val offloadedCount: Int,
    val estimatedTokensBefore: Int,
    val estimatedTokensAfter: Int,
    val prunedToolResultsCount: Int = 0,
    val usedFallback: Boolean = false,
    val fallbackReason: String? = null,
    val contextWindowUnknownWarning: Boolean = false,
    val reorientationNote: String? = null,
    val summariserPrompt: String? = null,
    val hardLimitReached: Boolean = false
)

fun interface ContextSummariser {
    /** Returns the compressed summary text, or null on failure. */
    suspend fun summarise(prompt: String, maxTokens: Int, temperature: Double): String?
}

/**
 * ContextEngine v2 (Phase C):
 * - Compresses at >= 55% of the model's real context window (hard stop at 85%; fallback 32k with warning flag).
 * - Order: (1) prune old tool results (> last 8 msgs) with first/last 10 lines + saved path,
 *          (2) iterative LLM summary of the middle region (no nested summaries),
 *          (3) keep last 8 messages verbatim,
 *          (4) never split a tool_call from its tool_result,
 *          (5) preserve pinned sections (goal, criteria, todos, rules) + C3 re-orientation line.
 * - Falls back to HeuristicCompactor on error/timeout (20 s) and reports compaction_fallback.
 */
object ContextManager {
    const val COMPACT_THRESHOLD_RATIO = 0.55
    const val HARD_STOP_RATIO = 0.85
    const val FALLBACK_CONTEXT_WINDOW = 32_000
    const val OFFLOAD_TOKEN_THRESHOLD = 4_000
    const val VERBATIM_TAIL_MESSAGES = 8
    const val PRUNE_HEAD_TAIL_LINES = 10
    const val PREVIEW_LINE_COUNT = 20
    const val SUMMARY_MAX_TOKENS = 1_500
    const val SUMMARY_TIMEOUT_MS = 20_000L
    const val REORIENTATION_LINE = "Context was compacted. Re-read any file you need before editing it."
    const val KEY_CONTEXT_THRESHOLD = "context_compaction_threshold_ratio"
    const val KEY_LOW_COST_MODE = "low_cost_mode"

    val SUMMARISER_SYSTEM_PROMPT: String = """
        You are compressing the working memory of an autonomous agent that will continue the task with ONLY this summary.
        Write the summary in the same language the Chairman uses. Use exactly these headings and keep concrete details:
        ## Goal and acceptance criteria
        ## Chairman's instructions and preferences (including corrections)
        ## Progress so far (what is DONE, with file paths and command results)
        ## Key findings (exact error messages, function/API names, numbers, URLs, decisions and the reason for each)
        ## Files created/changed (path — what changed)
        ## Open problems and next steps (ordered)
        Copy short critical snippets verbatim (error lines, signatures, paths). Do not invent anything. Do not add advice.
    """.trimIndent()

    fun resolveContextWindow(reportedWindow: Int): Pair<Int, Boolean> =
        if (reportedWindow > 0) reportedWindow.coerceAtLeast(4_096) to false
        else FALLBACK_CONTEXT_WINDOW to true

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

    fun usageRatio(pinnedTokens: Int, history: List<ChatMessage>, contextWindow: Int): Double {
        val (safeWindow, _) = resolveContextWindow(contextWindow)
        return (pinnedTokens + estimateTokens(history)).toDouble() / safeWindow.toDouble()
    }

    fun shouldCompact(
        pinnedTokens: Int,
        history: List<ChatMessage>,
        contextWindow: Int,
        thresholdRatio: Double = COMPACT_THRESHOLD_RATIO
    ): Boolean {
        val (safeWindow, _) = resolveContextWindow(contextWindow)
        val total = pinnedTokens + estimateTokens(history)
        return total >= (safeWindow * thresholdRatio.coerceIn(0.30, 0.85)).toInt()
    }

    /** Backward-compatible synchronous entry point (uses HeuristicCompactor). */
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
        val (safeWindow, unknownWindow) = resolveContextWindow(contextWindow)
        val beforeTokens = estimateTokens(history)
        var offloadedCount = 0

        // Offload oversized tool results (> ~4k tokens) to disk with 20-line preview stub
        val offloadedHistory = history.map { msg ->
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

        if (!shouldCompact(pinnedTokens, offloadedHistory, safeWindow) || offloadedHistory.size <= VERBATIM_TAIL_MESSAGES) {
            return CompactionResult(
                retainedHistory = offloadedHistory,
                stateBlock = existingStateBlock,
                compactedMessageCount = 0,
                offloadedCount = offloadedCount,
                estimatedTokensBefore = beforeTokens,
                estimatedTokensAfter = estimateTokens(offloadedHistory),
                contextWindowUnknownWarning = unknownWindow,
                hardLimitReached = usageRatio(pinnedTokens, offloadedHistory, safeWindow) >= HARD_STOP_RATIO
            )
        }

        val splitIndex = safeSplitIndex(offloadedHistory, VERBATIM_TAIL_MESSAGES)
        if (splitIndex <= 0) {
            return CompactionResult(
                retainedHistory = offloadedHistory,
                stateBlock = existingStateBlock,
                compactedMessageCount = 0,
                offloadedCount = offloadedCount,
                estimatedTokensBefore = beforeTokens,
                estimatedTokensAfter = estimateTokens(offloadedHistory),
                contextWindowUnknownWarning = unknownWindow,
                hardLimitReached = usageRatio(pinnedTokens, offloadedHistory, safeWindow) >= HARD_STOP_RATIO
            )
        }

        val older = offloadedHistory.subList(0, splitIndex)
        val tail = offloadedHistory.subList(splitIndex, offloadedHistory.size)
        val stateBlock = HeuristicCompactor.buildStateBlock(
            goal = goal,
            acceptanceCriteria = acceptanceCriteria,
            todoChecklist = todoChecklist,
            olderMessages = older,
            existingStateBlock = existingStateBlock
        )
        val newHistory = listOf(ChatMessage(MessageRole.USER, listOf(Part.Text(stateBlock)))) + tail
        return CompactionResult(
            retainedHistory = newHistory,
            stateBlock = stateBlock,
            compactedMessageCount = older.size,
            offloadedCount = offloadedCount,
            estimatedTokensBefore = beforeTokens,
            estimatedTokensAfter = estimateTokens(newHistory),
            usedFallback = true,
            contextWindowUnknownWarning = unknownWindow,
            reorientationNote = REORIENTATION_LINE,
            hardLimitReached = usageRatio(pinnedTokens, newHistory, safeWindow) >= HARD_STOP_RATIO
        )
    }

    /**
     * Full ContextEngine v2 pipeline with tool-result pruning, iterative LLM summariser,
     * pair-safe splitting, 20 s timeout, and HeuristicCompactor fallback.
     */
    suspend fun compactWithSummariser(
        goal: String,
        acceptanceCriteria: String,
        todoChecklist: String,
        pinnedRules: String = "",
        pinnedTokens: Int,
        history: List<ChatMessage>,
        contextWindow: Int,
        workspaceRoot: File? = null,
        projectId: String? = null,
        existingSummary: String = "",
        priorCompactedCount: Int = 0,
        thresholdRatio: Double = COMPACT_THRESHOLD_RATIO,
        forceManual: Boolean = false,
        lowCostMode: Boolean = false,
        timeoutMs: Long = SUMMARY_TIMEOUT_MS,
        summariser: ContextSummariser? = null,
        onFallbackViolation: (suspend (reason: String) -> Unit)? = null
    ): CompactionResult {
        val (safeWindow, unknownWindow) = resolveContextWindow(contextWindow)
        val beforeTokens = estimateTokens(history)
        val splitHint = (history.size - VERBATIM_TAIL_MESSAGES).coerceAtLeast(0)
        var offloadedCount = 0
        var prunedCount = 0

        // Step 1: prune tool results OLDER than the last 8 messages; offload any oversized (>4k tok) result
        val callArgsById = buildMap {
            history.forEach { msg ->
                msg.parts.filterIsInstance<Part.ToolCall>().forEach { put(it.id, it.argumentsJson) }
            }
        }
        val prunedHistory = history.mapIndexed { idx, msg ->
            val isOld = idx < splitHint
            val newParts = msg.parts.map { part ->
                if (part is Part.ToolResult) {
                    val tokens = PromptAssembler.approxTokens(part.content)
                    val lineCount = part.content.lines().size
                    when {
                        isOld && (lineCount > PRUNE_HEAD_TAIL_LINES * 2 + 2 || part.content.length > 1_000) -> {
                            prunedCount++
                            val savedPath = saveOffload(workspaceRoot, projectId, part.name, part.content)
                            if (savedPath != null) offloadedCount++
                            val argsSummary = callArgsById[part.toolCallId]?.replace("\n", " ")?.take(80).orEmpty()
                            val status = if (part.isError) "err" else "ok"
                            val lines = part.content.lines()
                            val head = lines.take(PRUNE_HEAD_TAIL_LINES).joinToString("\n")
                            val tail = lines.takeLast(PRUNE_HEAD_TAIL_LINES).joinToString("\n")
                            val omitted = (lines.size - PRUNE_HEAD_TAIL_LINES * 2).coerceAtLeast(0)
                            part.copy(
                                content = buildString {
                                    appendLine("[${part.name} $argsSummary → $status, ${lines.size} lines, saved to ${savedPath ?: "tool-output"}]")
                                    appendLine(head)
                                    if (omitted > 0) appendLine("... ($omitted lines omitted) ...")
                                    if (lines.size > PRUNE_HEAD_TAIL_LINES) append(tail)
                                }.trim()
                            )
                        }
                        tokens > OFFLOAD_TOKEN_THRESHOLD -> {
                            offloadedCount++
                            val savedPath = saveOffload(workspaceRoot, projectId, part.name, part.content)
                            val stub = part.content.lines().take(PREVIEW_LINE_COUNT).joinToString("\n")
                            part.copy(
                                content = "[Tool output offloaded (${part.content.length} chars) to ${savedPath ?: "tool-output"}]\n$stub"
                            )
                        }
                        else -> part
                    }
                } else part
            }
            msg.copy(parts = newParts)
        }

        val triggered = forceManual || shouldCompact(pinnedTokens, prunedHistory, safeWindow, thresholdRatio)
        if (!triggered || prunedHistory.size <= VERBATIM_TAIL_MESSAGES) {
            return CompactionResult(
                retainedHistory = prunedHistory,
                stateBlock = existingSummary,
                compactedMessageCount = 0,
                offloadedCount = offloadedCount,
                estimatedTokensBefore = beforeTokens,
                estimatedTokensAfter = estimateTokens(prunedHistory),
                prunedToolResultsCount = prunedCount,
                contextWindowUnknownWarning = unknownWindow,
                hardLimitReached = usageRatio(pinnedTokens, prunedHistory, safeWindow) >= HARD_STOP_RATIO
            )
        }

        // Step 2: compute pair-safe split preserving last 8 messages verbatim
        val splitIndex = safeSplitIndex(prunedHistory, VERBATIM_TAIL_MESSAGES)
        if (splitIndex <= 0) {
            return CompactionResult(
                retainedHistory = prunedHistory,
                stateBlock = existingSummary,
                compactedMessageCount = 0,
                offloadedCount = offloadedCount,
                estimatedTokensBefore = beforeTokens,
                estimatedTokensAfter = estimateTokens(prunedHistory),
                prunedToolResultsCount = prunedCount,
                contextWindowUnknownWarning = unknownWindow,
                hardLimitReached = usageRatio(pinnedTokens, prunedHistory, safeWindow) >= HARD_STOP_RATIO
            )
        }

        // Exclude any prior synthetic Run summary message from being re-nested inside the transcript
        val rawOlder = prunedHistory.subList(0, splitIndex)
        val priorSummaryFromHistory = rawOlder
            .firstOrNull { msg ->
                msg.role == MessageRole.USER && msg.parts.any {
                    it is Part.Text && it.text.trimStart().startsWith("## Run summary (compacted")
                }
            }?.parts?.filterIsInstance<Part.Text>()?.joinToString("\n") { it.text }
            ?.lineSequence()?.drop(1)?.joinToString("\n")?.trim().orEmpty()
        val effectivePriorSummary = existingSummary.ifBlank { priorSummaryFromHistory }
        val middleRegion = rawOlder.filterNot { msg ->
            msg.role == MessageRole.USER && msg.parts.any {
                it is Part.Text && it.text.trimStart().startsWith("## Run summary (compacted")
            }
        }
        val tail = prunedHistory.subList(splitIndex, prunedHistory.size)
        val totalCompacted = priorCompactedCount + middleRegion.size

        // Step 3: build exact C2 summariser prompt (iterative if prior summary exists)
        val prompt = buildSummariserPrompt(
            goal = goal,
            acceptanceCriteria = acceptanceCriteria,
            pinnedRules = pinnedRules,
            todoChecklist = todoChecklist,
            priorSummary = effectivePriorSummary,
            middleRegion = middleRegion
        )

        var usedFallback = false
        var fallbackReason: String? = null
        val summaryBody: String = if (summariser == null || lowCostMode) {
            usedFallback = true
            fallbackReason = if (lowCostMode) "low_cost_mode" else "summariser_unavailable"
            onFallbackViolation?.invoke(fallbackReason!!)
            HeuristicCompactor.buildStateBlock(goal, acceptanceCriteria, todoChecklist, middleRegion, effectivePriorSummary)
        } else {
            val result = try {
                withTimeoutOrNull(timeoutMs) {
                    summariser.summarise(prompt, SUMMARY_MAX_TOKENS, 0.0)
                }
            } catch (t: Throwable) {
                fallbackReason = t.message?.take(160) ?: t::class.simpleName ?: "summariser_error"
                null
            }
            if (!result.isNullOrBlank()) {
                result.trim()
            } else {
                usedFallback = true
                fallbackReason = fallbackReason ?: "timeout_or_empty_summary"
                onFallbackViolation?.invoke(fallbackReason!!)
                HeuristicCompactor.buildStateBlock(goal, acceptanceCriteria, todoChecklist, middleRegion, effectivePriorSummary)
            }
        }

        val wrappedSummary = buildString {
            appendLine("## Run summary (compacted $totalCompacted messages)")
            appendLine(summaryBody)
            appendLine()
            append(REORIENTATION_LINE)
        }.trim()

        val pinnedMsg = ChatMessage(MessageRole.USER, listOf(Part.Text(wrappedSummary)))
        val newHistory = listOf(pinnedMsg) + tail
        return CompactionResult(
            retainedHistory = newHistory,
            stateBlock = summaryBody,
            compactedMessageCount = middleRegion.size.coerceAtLeast(1),
            offloadedCount = offloadedCount,
            estimatedTokensBefore = beforeTokens,
            estimatedTokensAfter = estimateTokens(newHistory),
            prunedToolResultsCount = prunedCount,
            usedFallback = usedFallback,
            fallbackReason = fallbackReason,
            contextWindowUnknownWarning = unknownWindow,
            reorientationNote = REORIENTATION_LINE,
            summariserPrompt = prompt,
            hardLimitReached = usageRatio(pinnedTokens, newHistory, safeWindow) >= HARD_STOP_RATIO
        )
    }

    /**
     * Never split a `tool_call` from its matching `tool_result`.
     * Moves the split index backward until no message in `tail` references a `toolCallId`
     * emitted in `older`.
     */
    fun safeSplitIndex(history: List<ChatMessage>, keepLast: Int = VERBATIM_TAIL_MESSAGES): Int {
        if (history.size <= keepLast) return 0
        var split = history.size - keepLast
        while (split > 0) {
            val olderCallIds = history.subList(0, split)
                .flatMap { it.parts }
                .filterIsInstance<Part.ToolCall>()
                .map { it.id }
                .toSet()
            val tailResultCallIds = history.subList(split, history.size)
                .flatMap { it.parts }
                .filterIsInstance<Part.ToolResult>()
                .map { it.toolCallId }
                .toSet()
            val hasOrphan = tailResultCallIds.any { it in olderCallIds } ||
                history[split].role == MessageRole.TOOL
            if (!hasOrphan) break
            split--
        }
        return split
    }

    fun buildSummariserPrompt(
        goal: String,
        acceptanceCriteria: String,
        pinnedRules: String,
        todoChecklist: String,
        priorSummary: String,
        middleRegion: List<ChatMessage>
    ): String = buildString {
        appendLine(SUMMARISER_SYSTEM_PROMPT)
        appendLine()
        appendLine("=== PINNED CONTEXT ===")
        appendLine("Goal: ${goal.trim()}")
        if (acceptanceCriteria.isNotBlank()) appendLine("Acceptance Criteria: ${acceptanceCriteria.trim()}")
        if (pinnedRules.isNotBlank()) appendLine("Pinned Rules:\n${pinnedRules.trim().take(800)}")
        if (todoChecklist.isNotBlank()) appendLine("Todo Checklist:\n${todoChecklist.trim().take(800)}")
        if (priorSummary.isNotBlank()) {
            appendLine()
            appendLine("=== PREVIOUS SUMMARY (update this, do NOT nest it) ===")
            appendLine(priorSummary.trim())
        }
        appendLine()
        appendLine("=== NEW MESSAGES TO FOLD INTO SUMMARY (${middleRegion.size}) ===")
        middleRegion.forEachIndexed { idx, msg ->
            appendLine("[${idx + 1} ${msg.role.name}]")
            msg.parts.forEach { part ->
                when (part) {
                    is Part.Text -> appendLine(part.text.take(2_500))
                    is Part.ToolCall -> appendLine("TOOL_CALL ${part.name}(${part.argumentsJson.take(500)})")
                    is Part.ToolResult -> appendLine("TOOL_RESULT ${part.name} (err=${part.isError}): ${part.content.take(1_200)}")
                    is Part.File -> appendLine("FILE ${part.name}")
                    is Part.Image -> appendLine("[Image]")
                }
            }
        }
    }.trim()

    fun formatUsageReport(
        usedTokens: Int,
        contextWindow: Int,
        cacheHitPercent: Int,
        totalCostUsd: Double,
        compactions: Int = 0
    ): String {
        val (safeWindow, unknown) = resolveContextWindow(contextWindow)
        val pct = ((usedTokens.toDouble() / safeWindow) * 100.0).toInt().coerceIn(0, 999)
        val warn = if (unknown) " (window unknown — assumed 32k)" else ""
        return buildString {
            appendLine("Context usage: $usedTokens / $safeWindow tokens ($pct%)$warn")
            appendLine("Prompt cache hit: $cacheHitPercent%")
            appendLine("Run cost: $${"%.4f".format(totalCostUsd)}")
            append("Compactions: $compactions")
        }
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
