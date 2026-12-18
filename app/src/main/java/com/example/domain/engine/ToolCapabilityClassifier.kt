package com.example.domain.engine

/**
 * Shared classifier for tool safety/read-only parallelism and strict provider tool-calling errors.
 */
object ToolCapabilityClassifier {
    const val DOWNGRADE_TTL_MS = 24L * 60L * 60L * 1000L // 24 hours

    private val READ_ONLY_TOOLS = setOf(
        "file.read", "workspace.read", "workspace.list", "file.glob", "file.grep",
        "web.search", "web.read", "kb.search", "memory.search", "memory.read",
        "skill.list", "skill.view", "session.search", "board.list",
        "browser.text", "browser.links", "browser.screenshot", "image.view",
        "mcp.list_servers", "calc.eval", "calculator", "shell.read"
    )

    private val EXPLICIT_UNSUPPORTED_PHRASES = listOf(
        "does not support tool",
        "does not support function",
        "tools are not supported",
        "tool calling is not supported",
        "tool_choice is not supported",
        "function calling is not supported",
        "unknown field \"tools\"",
        "unknown field 'tools'",
        "unrecognized request argument supplied: tools",
        "unsupported parameter: 'tools'",
        "unsupported parameter: \"tools\"",
        "tools is not supported",
        "function_declarations is not supported",
        "no endpoints found that support tool use"
    )

    fun isReadOnly(toolName: String): Boolean {
        val clean = toolName.trim().lowercase()
        return clean in READ_ONLY_TOOLS || clean.startsWith("read.")
    }

    /**
     * Strict match only for explicit provider rejection of native tool calling.
     * Deliberately ignores generic HTTP 400 errors (which could be bad args or context limits).
     */
    fun isExplicitNativeToolUnsupportedError(errorMessage: String): Boolean {
        val lower = errorMessage.lowercase()
        return EXPLICIT_UNSUPPORTED_PHRASES.any { phrase -> lower.contains(phrase) }
    }

    fun isDowngradeExpired(lastProbedAt: Long?, nowMs: Long = System.currentTimeMillis()): Boolean {
        if (lastProbedAt == null || lastProbedAt <= 0L) return true
        return (nowMs - lastProbedAt) >= DOWNGRADE_TTL_MS
    }

    fun isLengthStopReason(finishReason: String?): Boolean {
        val normalized = finishReason?.trim()?.lowercase() ?: return false
        return normalized == "length" || normalized == "max_tokens" || normalized == "max_output_tokens"
    }
}
