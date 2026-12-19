package com.example.domain.usecases

data class SlashCommandEntry(
    val command: String,
    val description: String,
    val usage: String
)

/**
 * Unified SlashCommandRegistry (T18) covering routing, mode switching, rules, plan mode,
 * and self-test commands across DM, Solo, Playground, and Command composers.
 */
object UnifiedSlashCommandRegistry {
    val commands: List<SlashCommandEntry> = listOf(
        SlashCommandEntry("/model", "Switch the active model for this scope", "/model <model_id>"),
        SlashCommandEntry("/provider", "Switch the active provider for this scope", "/provider <provider_name>"),
        SlashCommandEntry("/route", "Inspect the active route and fallback chain", "/route"),
        SlashCommandEntry("/solo", "Force fast single-agent SOLO execution", "/solo <request>"),
        SlashCommandEntry("/project", "Force multi-department PROJECT pipeline", "/project <request>"),
        SlashCommandEntry("/plan", "Ask agent to propose a plan before acting", "/plan <goal>"),
        SlashCommandEntry("/rules", "Show pinned COMPANY_RULES.md toggles", "/rules"),
        SlashCommandEntry("/compress", "Manually compact the active run context", "/compress"),
        SlashCommandEntry("/usage", "Show context %, cached %, tokens, and run cost", "/usage"),
        SlashCommandEntry("/board", "Summarize persistent Kanban board cards", "/board"),
        SlashCommandEntry("/selftest", "Open or run the 12-task agent self-test suite", "/selftest"),
        SlashCommandEntry("/help", "List all available slash commands", "/help")
    )

    fun match(rawInput: String): SlashCommandEntry? {
        val token = rawInput.trim().substringBefore(' ').lowercase()
        if (!token.startsWith('/')) return null
        return commands.firstOrNull { it.command == token }
    }

    fun formatHelp(): String = commands.joinToString("\n") { "${it.usage} — ${it.description}" }
}
