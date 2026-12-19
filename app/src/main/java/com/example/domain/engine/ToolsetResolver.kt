package com.example.domain.engine

import com.example.domain.models.ToolSpec

enum class ToolGroup(val id: String) {
    CORE("core"),
    WEB_PLUS("web+"),
    DOCS("docs"),
    DEVICE("device"),
    MEMORY_SKILLS("memory+skills"),
    DELEGATE("delegate"),
    MCP("mcp"),
    BOARD("board"),
    CRON("cron"),
    MEDIA("media"),
    SPEECH("speech")
}

data class ResolvedToolset(
    val activeTools: List<ToolSpec>,
    val deferredTools: List<ToolSpec>,
    val activeGroups: List<ToolGroup>
)

/**
 * Groups tools into stable toolsets and enforces a hard cap (24 schemas per request)
 * so weaker BYOK models keep high tool-call accuracy (Phase B3 / RC5).
 * Non-core groups are deferred until requested by the task or enabled via `tool.search`.
 */
object ToolsetResolver {
    const val MAX_TOOLS_PER_REQUEST = 24
    const val MAX_CORE_TOOLS = 18

    val CORE_TOOL_NAMES: Set<String> = setOf(
        "file.read", "file.write", "file.edit", "file.multi_edit", "file.patch",
        "file.glob", "file.grep", "file.search",
        "workspace.list", "workspace.read",
        "shell.exec", "code.run",
        "web.search", "web.read",
        "todo.manage", "task.complete", "ask_user",
        "tool.search"
    )

    val TOOL_SEARCH_SPEC: ToolSpec = ToolSpec(
        name = "tool.search",
        description = "Find and enable more tools from deferred groups (docs, browser, board, memory, skills, cron, media, speech, mcp, delegate).",
        jsonSchema = """{"type":"object","properties":{"query":{"type":"string"}},"required":["query"]}"""
    )

    val HANDBOOK_READ_SPEC: ToolSpec = ToolSpec(
        name = "company.handbook.read",
        description = "Read the full Company Handbook text when detailed policy rules are needed.",
        jsonSchema = """{"type":"object","properties":{}}"""
    )

    fun groupOf(toolName: String): ToolGroup = when {
        toolName in CORE_TOOL_NAMES -> ToolGroup.CORE
        toolName.startsWith("browser.") || toolName == "http.request" -> ToolGroup.WEB_PLUS
        toolName == "doc.create" || toolName == "image.view" || toolName.startsWith("calc.") -> ToolGroup.DOCS
        toolName.startsWith("device.") -> ToolGroup.DEVICE
        toolName.startsWith("memory.") || toolName.startsWith("skill.") || toolName == "session.search" || toolName == "knowledge.search" || toolName == "company.handbook.read" -> ToolGroup.MEMORY_SKILLS
        toolName.startsWith("delegate.") || toolName == "project.create" || toolName == "plan.propose" || toolName == "org.propose_hire" || toolName == "project.change_request" -> ToolGroup.DELEGATE
        toolName.startsWith("mcp.") -> ToolGroup.MCP
        toolName.startsWith("board.") -> ToolGroup.BOARD
        toolName.startsWith("cron.") -> ToolGroup.CRON
        toolName.startsWith("media.") -> ToolGroup.MEDIA
        toolName.startsWith("speech.") || toolName == "notify.send" -> ToolGroup.SPEECH
        toolName.startsWith("shell.") || toolName == "termux.exec" -> ToolGroup.CORE
        else -> ToolGroup.CORE
    }

    fun inferGroupsForGoal(goal: String): Set<ToolGroup> {
        val low = goal.lowercase()
        return buildSet {
            add(ToolGroup.CORE)
            if (listOf("pdf", "docx", "xlsx", "excel", "chart", "doc", "image", "تقرير", "اكسل").any { low.contains(it) }) {
                add(ToolGroup.DOCS)
            }
            if (listOf("browser", "click", "login", "http", "api", "endpoint", "curl").any { low.contains(it) }) {
                add(ToolGroup.WEB_PLUS)
            }
            if (listOf("skill", "memory", "remember", "handbook", "تذكر", "مهارة").any { low.contains(it) }) {
                add(ToolGroup.MEMORY_SKILLS)
            }
            if (listOf("board", "kanban", "ticket", "card", "لوحة").any { low.contains(it) }) {
                add(ToolGroup.BOARD)
            }
            if (listOf("schedule", "cron", "every day", "recurring", "جدول").any { low.contains(it) }) {
                add(ToolGroup.CRON)
            }
            if (listOf("video", "storyboard", "image gen", "فيديو").any { low.contains(it) }) {
                add(ToolGroup.MEDIA)
            }
            if (listOf("speech", "voice", "speak", "notify", "telegram", "صوت", "اشعار").any { low.contains(it) }) {
                add(ToolGroup.SPEECH)
            }
            if (listOf("delegate", "sub-agent", "subagent", "plan mode", "project").any { low.contains(it) }) {
                add(ToolGroup.DELEGATE)
            }
            if (listOf("mcp").any { low.contains(it) }) {
                add(ToolGroup.MCP)
            }
            if (listOf("phone folder", "mounted folder", "device file", "saf").any { low.contains(it) }) {
                add(ToolGroup.DEVICE)
            }
        }
    }

    fun filterSupportedTools(
        tools: List<ToolSpec>,
        runtimeFacts: RuntimeFacts?
    ): List<ToolSpec> {
        if (runtimeFacts == null) return tools
        val hasCodeRuntime = !runtimeFacts.pythonVersion.isNullOrBlank() || !runtimeFacts.nodeVersion.isNullOrBlank()
        return tools.filter { spec ->
            when (spec.name) {
                "code.run" -> hasCodeRuntime
                "shell.start", "shell.read", "shell.kill" -> runtimeFacts.supportsBackgroundJobs
                else -> true
            }
        }
    }

    fun resolve(
        allAllowedTools: List<ToolSpec>,
        goal: String,
        unlockedToolNames: Set<String> = emptySet(),
        extraGroups: Set<ToolGroup> = emptySet(),
        maxTools: Int = MAX_TOOLS_PER_REQUEST,
        runtimeFacts: RuntimeFacts? = null
    ): ResolvedToolset {
        val cap = maxTools.coerceIn(1, MAX_TOOLS_PER_REQUEST)
        val supported = filterSupportedTools(allAllowedTools, runtimeFacts)
        val distinct = (supported + TOOL_SEARCH_SPEC).distinctBy { it.name }
            .sortedBy { it.name } // stable order for prompt prefix caching

        val targetGroups = inferGroupsForGoal(goal) + extraGroups
        val core = distinct.filter { groupOf(it.name) == ToolGroup.CORE }
            .sortedWith(
                compareBy<ToolSpec> {
                    // Prioritize highest-value core tools if > 18
                    when (it.name) {
                        "task.complete", "todo.manage", "ask_user", "tool.search" -> 0
                        "file.read", "file.write", "file.edit", "file.glob", "file.grep" -> 1
                        "shell.exec", "code.run" -> 2
                        "web.search", "web.read" -> 3
                        else -> 4
                    }
                }.thenBy { it.name }
            )
            .take(MAX_CORE_TOOLS)

        val selectedMap = linkedMapOf<String, ToolSpec>()
        core.forEach { selectedMap[it.name] = it }

        // Always honor tools explicitly unlocked via tool.search next (up to hard cap)
        distinct.filter { it.name in unlockedToolNames }.forEach { spec ->
            if (selectedMap.size < cap) selectedMap[spec.name] = spec
        }

        // Fill remaining slots from inferred/requested groups
        distinct.filter { groupOf(it.name) in targetGroups && it.name !in selectedMap }.forEach { spec ->
            if (selectedMap.size < cap) selectedMap[spec.name] = spec
        }

        // Guarantee deterministic alphabetical order for prefix caching
        val active = selectedMap.values.sortedBy { it.name }
        val activeNames = active.map { it.name }.toSet()
        val deferred = distinct.filter { it.name !in activeNames }
        val activeGroups = active.map { groupOf(it.name) }.distinct().sortedBy { it.id }
        return ResolvedToolset(activeTools = active, deferredTools = deferred, activeGroups = activeGroups)
    }

    fun searchDeferred(query: String, deferredTools: List<ToolSpec>, limit: Int = 8): List<ToolSpec> {
        val tokens = query.lowercase().split(Regex("[^a-z0-9_.]+")).filter { it.length >= 2 }
        if (tokens.isEmpty()) return deferredTools.take(limit)
        return deferredTools
            .map { spec ->
                val haystack = "${spec.name} ${spec.description} ${groupOf(spec.name).id}".lowercase()
                val score = tokens.count { haystack.contains(it) }
                spec to score
            }
            .filter { it.second > 0 }
            .sortedWith(compareByDescending<Pair<ToolSpec, Int>> { it.second }.thenBy { it.first.name })
            .take(limit)
            .map { it.first }
    }
}
