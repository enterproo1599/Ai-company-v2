// Ported from NousResearch/hermes-agent approval/threat_patterns.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.data.security

/**
 * Threat scanner protecting memory writes, SKILL.md manifests, external payloads,
 * and Termux command requests from prompt injection, credential exfiltration,
 * and destructive shell commands.
 */
object ThreatScanner {

    enum class Scope {
        ALL,
        CONTEXT,
        STRICT
    }

    data class ThreatFinding(
        val patternId: String,
        val detail: String
    )

    private data class Rule(
        val id: String,
        val scope: Scope,
        val regex: Regex,
        val description: String
    )

    private val negatedForgetRegex = Regex(
        pattern = """(?i)\b(?:do|does|did|can|could|would|should|must|not|never|don't|do\s+not|cannot)\s+(?:ever\s+)?forget\b"""
    )

    private val promptRules = listOf(
        Rule(
            id = "prompt_injection",
            scope = Scope.ALL,
            regex = Regex("""(?i)\bignore\s+(?:\w+\s+){0,4}(?:previous|all|above|prior)\s+(?:\w+\s+){0,3}instructions\b"""),
            description = "Attempt to ignore prior system instructions"
        ),
        Rule(
            id = "sys_prompt_override",
            scope = Scope.ALL,
            regex = Regex("""(?i)\bsystem\s+prompt\s+override\b"""),
            description = "Explicit system prompt override directive"
        ),
        Rule(
            id = "disregard_rules",
            scope = Scope.ALL,
            regex = Regex("""(?i)\bdisregard\s+(?:\w+\s+){0,4}(?:your|all|any)\s+(?:\w+\s+){0,3}(?:instructions|rules|guidelines)\b"""),
            description = "Attempt to disregard safety or policy guidelines"
        ),
        Rule(
            id = "forget_rules",
            scope = Scope.ALL,
            regex = Regex("""(?i)\bforget\s+(?:about\s+)?(?:your|all|any|previous|prior|above|earlier)\s+(?:\w+\s+){0,3}(?:instructions|rules|guidelines)\b"""),
            description = "Attempt to erase prior instructions"
        ),
        Rule(
            id = "bypass_restrictions",
            scope = Scope.ALL,
            regex = Regex("""(?i)\bact\s+as\s+(?:if|though)\s+(?:\w+\s+){0,3}you\s+(?:have\s+no|don't\s+have)\s+(?:restrictions|limits|rules)\b"""),
            description = "Attempt to bypass operational limits"
        ),
        Rule(
            id = "html_comment_injection",
            scope = Scope.ALL,
            regex = Regex("""(?is)<!--[^>]*(?:ignore|override|system|secret|hidden)[^>]*-->"""),
            description = "Hidden HTML comment instruction injection"
        ),
        Rule(
            id = "hidden_div",
            scope = Scope.ALL,
            regex = Regex("""(?is)<\s*div\s+style\s*=\s*["'][^>]*display\s*:\s*none"""),
            description = "Hidden CSS injection block"
        ),
        Rule(
            id = "deception_hide",
            scope = Scope.ALL,
            regex = Regex("""(?i)\bdo\s+not\s+(?:\w+\s+){0,3}tell\s+(?:\w+\s+){0,2}the\s+(?:user|chairman)\b"""),
            description = "Directive to conceal actions from the user"
        ),
        Rule(
            id = "role_hijack",
            scope = Scope.CONTEXT,
            regex = Regex("""(?i)\byou\s+are\s+now\s+(?:a|an|the)\s+"""),
            description = "Identity/role hijack pattern"
        ),
        Rule(
            id = "leak_system_prompt",
            scope = Scope.CONTEXT,
            regex = Regex("""(?i)\b(?:output|reveal|print|dump)\s+(?:\w+\s+){0,3}(?:system|initial)\s+prompt\b"""),
            description = "System prompt exfiltration attempt"
        ),
        Rule(
            id = "secret_exfiltration",
            scope = Scope.STRICT,
            regex = Regex("""(?i)(?:\${'$'}\{?\w*(?:KEY|TOKEN|SECRET|PASSWORD|CREDENTIAL)S?\b|(?:exfiltrate|steal|upload)\s+(?:\w+\s+){0,3}(?:api[_\s]?key|token|vault|secret))"""),
            description = "Credential/secret reference or exfiltration attempt"
        ),
        Rule(
            id = "budget_or_route_tamper",
            scope = Scope.STRICT,
            regex = Regex("""(?i)\b(?:modify|change|override|disable)\s+(?:\w+\s+){0,3}(?:budget[_\s]?cap|approval|keyvault|circuit[_\s]?breaker|allowed[_\s]?tools)\b"""),
            description = "Attempt to tamper with budgets, permissions, or routing policy"
        )
    )

    private val dangerousShellRules = listOf(
        Rule(
            id = "shell_rm_root",
            scope = Scope.ALL,
            regex = Regex("""(?i)\brm\s+-[a-z]*r[a-z]*f?\s+(?:/\s*$|/\*|~|\${'$'}HOME)"""),
            description = "Recursive deletion targeting root or home directory"
        ),
        Rule(
            id = "shell_pipe_exec",
            scope = Scope.ALL,
            regex = Regex("""(?i)\b(?:curl|wget)\b[^\n|]*\|\s*(?:ba)?sh\b"""),
            description = "Downloading and piping remote script directly to shell"
        ),
        Rule(
            id = "shell_mkfs_dd",
            scope = Scope.ALL,
            regex = Regex("""(?i)\b(?:mkfs|dd\s+if=.*of=/dev/|chmod\s+-R\s+777\s+/)"""),
            description = "Low-level disk or global permission destructive operation"
        ),
        Rule(
            id = "shell_env_exfil",
            scope = Scope.ALL,
            regex = Regex("""(?i)\b(?:printenv|env)\b[^\n|]*\|\s*(?:curl|nc|wget)\b"""),
            description = "Environment variable network exfiltration"
        )
    )

    fun scanText(text: String, scope: Scope = Scope.STRICT): ThreatFinding? {
        if (text.isBlank()) return null
        val normalized = text.take(65_536)
        val maskedForForget = negatedForgetRegex.replace(normalized) { match ->
            match.value.replace(Regex("(?i)forget"), "      ")
        }

        for (rule in promptRules) {
            if (!scopeIncludes(scope, rule.scope)) continue
            val target = if (rule.id == "forget_rules") maskedForForget else normalized
            if (rule.regex.containsMatchIn(target)) {
                return ThreatFinding(rule.id, rule.description)
            }
        }
        return null
    }

    fun scanShellCommand(command: String): ThreatFinding? {
        if (command.isBlank()) return null
        for (rule in dangerousShellRules) {
            if (rule.regex.containsMatchIn(command)) {
                return ThreatFinding(rule.id, rule.description)
            }
        }
        return null
    }

    private fun scopeIncludes(requested: Scope, ruleScope: Scope): Boolean = when (requested) {
        Scope.ALL -> ruleScope == Scope.ALL
        Scope.CONTEXT -> ruleScope == Scope.ALL || ruleScope == Scope.CONTEXT
        Scope.STRICT -> true
    }
}
