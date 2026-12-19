package com.example.domain.models

/**
 * Explicit Role Capability Profiles (replaces blanket Hermes/Termux grants to every employee).
 */
enum class RoleCapabilityProfile(val allowedTools: Set<String>) {
    READ_ONLY_RESEARCH(
        setOf(
            "web.search", "web.read", "web.read_fallback",
            "browser.open", "browser.text", "browser.links", "browser.screenshot",
            "file.read", "file.glob", "file.grep", "workspace.read", "workspace.list",
            "kb.search", "memory.search", "session.search", "skill.list", "skill.view",
            "board.list", "image.view", "calc.eval"
        )
    ),
    WRITER(
        setOf(
            "web.search", "web.read", "file.read", "file.write", "file.edit",
            "workspace.read", "workspace.write", "workspace.list", "doc.create",
            "kb.search", "memory.search", "skill.list", "skill.view",
            "board.list", "board.update", "media.image", "media.video"
        )
    ),
    ANALYST(
        setOf(
            "web.search", "web.read", "file.read", "file.write", "file.glob", "file.grep",
            "workspace.read", "workspace.write", "doc.create", "code.run", "calc.eval",
            "kb.search", "memory.search", "board.list", "board.create", "board.update",
            "image.view"
        )
    ),
    ENGINEER(
        setOf(
            "file.read", "file.write", "file.edit", "file.multi_edit", "file.patch",
            "file.glob", "file.grep", "workspace.read", "workspace.write", "workspace.list",
            "shell.exec", "shell.start", "shell.read", "shell.kill", "code.run",
            "http.request", "web.search", "web.read", "browser.open", "browser.text",
            "browser.links", "browser.click", "browser.type", "browser.screenshot",
            "mcp.list_servers", "doc.create", "board.list", "board.create", "board.update", "board.move",
            "skill.list", "skill.view", "memory.search", "delegate.task", "image.view"
        )
    ),
    OPERATOR(
        setOf(
            "shell.exec", "shell.start", "shell.read", "shell.kill", "http.request",
            "notify.send", "speech.say", "speech.listen", "board.list", "board.create",
            "board.update", "board.move", "mcp.list_servers", "cron.list", "cron.create",
            "file.read", "file.write", "workspace.list", "workspace.read"
        )
    ),
    EXECUTIVE(
        setOf(
            "web.search", "web.read", "file.read", "file.write", "workspace.read", "workspace.write",
            "doc.create", "delegate.task", "project.create", "plan.propose",
            "board.list", "board.create", "board.update", "board.move",
            "notify.send", "memory.search", "session.search", "skill.list", "skill.view",
            "kb.search", "mcp.list_servers"
        )
    );

    companion object {
        fun inferForEmployee(employeeId: String, title: String): RoleCapabilityProfile {
            val id = employeeId.lowercase()
            val t = title.lowercase()
            return when {
                id in setOf("emp_ceo", "emp_coo", "emp_pmo", "emp_cqo") || t.contains("chief") || t.contains("ceo") || t.contains("founder") || t.contains("director") || t.contains("head") -> EXECUTIVE
                t.contains("engineer") || t.contains("developer") || t.contains("architect") || t.contains("qa") || t.contains("security") || t.contains("devops") -> ENGINEER
                t.contains("ops") || t.contains("operator") || t.contains("support") -> OPERATOR
                t.contains("analyst") || t.contains("finance") || t.contains("cfo") || t.contains("data") -> ANALYST
                t.contains("writer") || t.contains("content") || t.contains("copy") || t.contains("marketing") || t.contains("design") -> WRITER
                else -> READ_ONLY_RESEARCH
            }
        }
    }
}
