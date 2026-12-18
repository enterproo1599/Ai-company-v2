package com.example.domain.safety

import com.example.data.security.ThreatScanner

enum class SafetyMode {
    CAREFUL,
    AUTO,
    FULL_TRUST;

    companion object {
        fun fromSetting(raw: String?): SafetyMode = when (raw?.trim()?.uppercase()) {
            "CAREFUL" -> CAREFUL
            "FULL_TRUST" -> FULL_TRUST
            else -> AUTO
        }
    }
}

enum class SafetyTier {
    TIER_0_READ_ONLY,
    TIER_1_WORKSPACE,
    TIER_2_ELEVATED,
    HARD_DENY
}

data class SafetyDecision(
    val tier: SafetyTier,
    val requiresApproval: Boolean,
    val denied: Boolean,
    val reason: String
)

/**
 * Deterministic safety policy replacing brittle narrow command allowlists.
 * Tier 0: Read-only inspection -> always allowed
 * Tier 1: Workspace-scoped commands/writes -> auto in AUTO/FULL_TRUST, ask in CAREFUL
 * Tier 2: Installs, pipe-to-shell, git push, outside-workspace writes, mass delete -> ask unless FULL_TRUST
 * Hard-deny: rm -rf /, mkfs, dd to /dev, env exfil, ThreatScanner hits -> always denied
 */
object SafetyPolicy {

    private val HARD_DENY_PATTERNS = listOf(
        Regex("\\brm\\s+-[a-z]*r[a-z]*f\\s+/($|\\s|\\*)"),
        Regex(":\\(\\)\\s*\\{\\s*:\\|:\\s*&\\s*\\};:"),
        Regex("\\bmkfs\\.[a-z0-9]+\\s+/dev/"),
        Regex("\\bdd\\s+if=.+\\s+of=/dev/")
    )

    private val TIER2_PATTERNS = listOf(
        Regex("(?i)(curl|wget)\\b.*\\|\\s*(sh|bash|zsh)"),
        Regex("(?i)\\bgit\\s+push\\b"),
        Regex("(?i)\\b(pkg|apt|apt-get|pip|pip3|npm|yarn|pnpm)\\s+install\\b"),
        Regex("(?i)\\brm\\s+-rf\\b"),
        Regex("(?i)\\bchmod\\s+777\\b"),
        Regex("(?i)\\bsudo\\b")
    )

    private val READ_ONLY_CMD_PREFIXES = listOf(
        "ls", "pwd", "cat ", "head ", "tail ", "wc ", "grep ", "find ", "echo ",
        "python --version", "python3 --version", "node --version", "git status", "git log", "git diff"
    )

    fun evaluateCommand(command: String, mode: SafetyMode): SafetyDecision {
        val clean = command.trim()
        if (clean.isEmpty()) {
            return SafetyDecision(SafetyTier.HARD_DENY, requiresApproval = false, denied = true, reason = "Empty command")
        }
        HARD_DENY_PATTERNS.firstOrNull { it.containsMatchIn(clean) }?.let {
            return SafetyDecision(SafetyTier.HARD_DENY, requiresApproval = false, denied = true, reason = "Matched hard-deny destructive pattern")
        }
        ThreatScanner.scanShellCommand(clean)?.let { finding ->
            return SafetyDecision(SafetyTier.HARD_DENY, requiresApproval = false, denied = true, reason = "ThreatScanner: ${finding.detail}")
        }
        if (TIER2_PATTERNS.any { it.containsMatchIn(clean) }) {
            return SafetyDecision(
                tier = SafetyTier.TIER_2_ELEVATED,
                requiresApproval = mode != SafetyMode.FULL_TRUST,
                denied = false,
                reason = "Elevated command (install / git push / pipe-to-shell / recursive delete)"
            )
        }
        val lower = clean.lowercase()
        val isReadOnly = READ_ONLY_CMD_PREFIXES.any { lower == it.trim() || lower.startsWith(it) } &&
            !clean.contains('>') && !clean.contains('|') && !clean.contains("&&") && !clean.contains(';')
        if (isReadOnly) {
            return SafetyDecision(SafetyTier.TIER_0_READ_ONLY, requiresApproval = false, denied = false, reason = "Read-only command")
        }
        return SafetyDecision(
            tier = SafetyTier.TIER_1_WORKSPACE,
            requiresApproval = mode == SafetyMode.CAREFUL,
            denied = false,
            reason = "Workspace-scoped execution"
        )
    }
}
