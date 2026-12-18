package com.example.domain.engine

import com.example.data.room.dao.StorageDao
import com.example.data.room.entity.SettingEntity
import java.io.File

data class EnforcedRuleToggles(
    val noWriteOutsideWorkspace: Boolean = true,
    val alwaysCiteSources: Boolean = true,
    val askBeforeSpendOrSend: Boolean = true,
    val replyInArabic: Boolean = false,
    val noShellWithoutApproval: Boolean = false
)

/**
 * Manages pinned COMPANY_RULES.md (global) and PROJECT_RULES.md (per project),
 * plus toggle-to-hook mappings that HookEngine enforces in Kotlin code.
 */
class RulesManager(
    private val storageDao: StorageDao,
    private val workspaceRootDir: File? = null
) {
    companion object {
        const val KEY_COMPANY_RULES_MD = "company_rules_md"
        const val KEY_PROJECT_RULES_PREFIX = "project_rules_md_"
        const val KEY_RULE_NO_OUTSIDE_WORKSPACE = "rule_no_outside_workspace"
        const val KEY_RULE_ALWAYS_CITE_SOURCES = "rule_always_cite_sources"
        const val KEY_RULE_ASK_BEFORE_SPEND_OR_SEND = "rule_ask_before_spend_or_send"
        const val KEY_RULE_REPLY_IN_ARABIC = "rule_reply_in_arabic"
        const val KEY_RULE_NO_SHELL_WITHOUT_APPROVAL = "rule_no_shell_without_approval"

        val DEFAULT_COMPANY_RULES = """
            # COMPANY_RULES.md (Pinned & Enforced)
            - Never write outside the workspace without explicit Chairman approval.
            - Never claim a file exists, a command passed, or a source says X unless verified in this run's tool trace.
            - Always cite real URLs returned by search/read tools when making factual web claims.
            - Ask before spending significant money or sending external messages.
            - Never echo or leak API keys, tokens, or credentials in outputs or files.
            - Reply in the Chairman's language (Arabic if requested in Arabic, English if in English).
        """.trimIndent()
    }

    suspend fun getToggles(): EnforcedRuleToggles = EnforcedRuleToggles(
        noWriteOutsideWorkspace = storageDao.getSetting(KEY_RULE_NO_OUTSIDE_WORKSPACE) != "false",
        alwaysCiteSources = storageDao.getSetting(KEY_RULE_ALWAYS_CITE_SOURCES) != "false",
        askBeforeSpendOrSend = storageDao.getSetting(KEY_RULE_ASK_BEFORE_SPEND_OR_SEND) != "false",
        replyInArabic = storageDao.getSetting(KEY_RULE_REPLY_IN_ARABIC) == "true",
        noShellWithoutApproval = storageDao.getSetting(KEY_RULE_NO_SHELL_WITHOUT_APPROVAL) == "true"
    )

    suspend fun saveToggles(toggles: EnforcedRuleToggles) {
        storageDao.putSetting(SettingEntity(KEY_RULE_NO_OUTSIDE_WORKSPACE, toggles.noWriteOutsideWorkspace.toString()))
        storageDao.putSetting(SettingEntity(KEY_RULE_ALWAYS_CITE_SOURCES, toggles.alwaysCiteSources.toString()))
        storageDao.putSetting(SettingEntity(KEY_RULE_ASK_BEFORE_SPEND_OR_SEND, toggles.askBeforeSpendOrSend.toString()))
        storageDao.putSetting(SettingEntity(KEY_RULE_REPLY_IN_ARABIC, toggles.replyInArabic.toString()))
        storageDao.putSetting(SettingEntity(KEY_RULE_NO_SHELL_WITHOUT_APPROVAL, toggles.noShellWithoutApproval.toString()))
    }

    suspend fun getCompanyRulesMarkdown(): String {
        val dbValue = storageDao.getSetting(KEY_COMPANY_RULES_MD)?.trim()
        if (!dbValue.isNullOrEmpty()) return dbValue
        val file = workspaceRootDir?.let { File(it, "COMPANY_RULES.md") }
        if (file != null && file.exists() && file.canRead()) {
            val content = runCatching { file.readText().trim() }.getOrNull()
            if (!content.isNullOrEmpty()) return content
        }
        return DEFAULT_COMPANY_RULES
    }

    suspend fun saveCompanyRulesMarkdown(markdown: String) {
        val clean = markdown.trim().ifEmpty { DEFAULT_COMPANY_RULES }
        storageDao.putSetting(SettingEntity(KEY_COMPANY_RULES_MD, clean))
        workspaceRootDir?.let { root ->
            runCatching {
                root.mkdirs()
                File(root, "COMPANY_RULES.md").writeText(clean)
            }
        }
    }

    suspend fun getProjectRulesMarkdown(projectId: String?): String {
        if (projectId.isNullOrBlank()) return ""
        val dbValue = storageDao.getSetting("$KEY_PROJECT_RULES_PREFIX$projectId")?.trim()
        if (!dbValue.isNullOrEmpty()) return dbValue
        val file = workspaceRootDir?.let { File(it, "projects/$projectId/PROJECT_RULES.md") }
        if (file != null && file.exists() && file.canRead()) {
            return runCatching { file.readText().trim() }.getOrDefault("")
        }
        return ""
    }

    suspend fun saveProjectRulesMarkdown(projectId: String, markdown: String) {
        val clean = markdown.trim()
        storageDao.putSetting(SettingEntity("$KEY_PROJECT_RULES_PREFIX$projectId", clean))
        workspaceRootDir?.let { root ->
            runCatching {
                val dir = File(root, "projects/$projectId")
                dir.mkdirs()
                File(dir, "PROJECT_RULES.md").writeText(clean)
            }
        }
    }

    suspend fun buildPinnedRulesBlock(projectId: String?): String {
        val company = getCompanyRulesMarkdown()
        val project = getProjectRulesMarkdown(projectId)
        val toggles = getToggles()
        return buildString {
            appendLine(company)
            if (project.isNotBlank()) {
                appendLine()
                appendLine("# PROJECT_RULES.md (Pinned & Enforced)")
                appendLine(project)
            }
            appendLine()
            appendLine("# Enforced Hook Toggles")
            appendLine("- no_write_outside_workspace=${toggles.noWriteOutsideWorkspace}")
            appendLine("- always_cite_sources=${toggles.alwaysCiteSources}")
            appendLine("- ask_before_spend_or_send=${toggles.askBeforeSpendOrSend}")
            appendLine("- reply_in_arabic=${toggles.replyInArabic}")
            appendLine("- no_shell_without_approval=${toggles.noShellWithoutApproval}")
        }.trim()
    }
}
