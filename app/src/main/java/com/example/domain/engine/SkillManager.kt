// Ported/adapted from NousResearch/hermes-agent tools/skills_tool.py, tools/skill_manager_tool.py,
// and agent/skill_commands.py (commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
package com.example.domain.engine

import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.SkillEntity
import com.example.data.security.ThreatScanner
import com.example.data.tools.HermesToolExtension
import com.example.domain.models.RoleToolCatalog
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.nio.charset.StandardCharsets
import java.util.UUID
import java.util.zip.ZipEntry
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream

data class ParsedSkillManifest(
    val name: String,
    val description: String,
    val category: String,
    val tags: List<String>,
    val version: String,
    val markdownBody: String
)

/**
 * Manages agentskills.io-compatible SKILL.md playbooks natively in Kotlin:
 * - Parses/serializes YAML frontmatter + Markdown body
 * - Scans every imported/created/patched skill via ThreatScanner (data-only, never executes scripts)
 * - Selects relevant skills for employee turns and tracks usage/success stats
 * - Autonomously extracts reusable SKILL.md playbooks after complex multi-tool tasks
 */
class SkillManager(
    private val database: AppDatabase,
    private val operationRecorder: OperationEventRecorder? = null
) : HermesToolExtension {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        const val KEY_SKILLS_ENABLED = "hermes_skills_enabled"
        const val KEY_AUTO_SKILL_CREATE = "hermes_auto_skill_create"
        const val MIN_TOOL_CALLS_FOR_AUTO_SKILL = 3
        const val MIN_STEPS_FOR_AUTO_SKILL = 3
        const val MAX_SKILL_INDEX_LINES = 40
        const val MAX_SKILL_INDEX_TOKENS = 1_200

        private val NAME_SANITIZE_REGEX = Regex("[^a-z0-9\\-]+")

        /**
         * BM25 progressive disclosure index builder: ranks skills by BM25 over name/description/tags
         * plus recency and success rate, capped strictly at [maxLines] and [maxTokens].
         */
        fun buildSkillIndex(
            query: String,
            skills: List<SkillEntity>,
            statsBySkillId: Map<String, com.example.data.room.entity.SkillStatsEntity> = emptyMap(),
            maxLines: Int = MAX_SKILL_INDEX_LINES,
            maxTokens: Int = MAX_SKILL_INDEX_TOKENS,
            nowMs: Long = System.currentTimeMillis()
        ): List<String> {
            val enabled = skills.filter { it.enabled && it.trusted }
            if (enabled.isEmpty()) return emptyList()
            val queryTokens = query.lowercase()
                .split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.length >= 2 }
                .distinct()

            val docs = enabled.map { s ->
                val text = "${s.name.replace('-', ' ')} ${s.description} ${s.tagsJson}".lowercase()
                val tokens = text.split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length >= 2 }
                s to tokens
            }
            val avgDocLen = docs.map { it.second.size }.average().coerceAtLeast(1.0)
            val df = mutableMapOf<String, Int>()
            queryTokens.forEach { qt ->
                df[qt] = docs.count { qt in it.second }
            }
            val n = docs.size.toDouble()
            val k1 = 1.5
            val b = 0.75

            val ranked = docs.map { (skill, docTokens) ->
                var bm25 = 0.0
                if (queryTokens.isNotEmpty() && docTokens.isNotEmpty()) {
                    val dl = docTokens.size.toDouble()
                    for (qt in queryTokens) {
                        val tf = docTokens.count { it == qt }.toDouble()
                        if (tf <= 0.0) continue
                        val docFreq = (df[qt] ?: 0).toDouble()
                        val idf = kotlin.math.ln(1.0 + (n - docFreq + 0.5) / (docFreq + 0.5))
                        bm25 += idf * (tf * (k1 + 1.0)) / (tf + k1 * (1.0 - b + b * (dl / avgDocLen)))
                    }
                }
                val stats = statsBySkillId[skill.id]
                val uses = stats?.uses ?: skill.usageCount
                val successes = stats?.successes ?: skill.successCount
                val successRate = if (uses > 0) successes.toDouble() / uses else 0.5
                val ageDays = ((nowMs - (stats?.lastUsedAt ?: skill.updatedAt)).coerceAtLeast(0L)) / 86_400_000.0
                val recencyBoost = 1.0 / (1.0 + ageDays / 14.0)
                val totalScore = bm25 * 10.0 + successRate * 2.0 + recencyBoost
                Triple(skill, stats, totalScore)
            }.sortedWith(compareByDescending<Triple<SkillEntity, com.example.data.room.entity.SkillStatsEntity?, Double>> { it.third }.thenBy { it.first.name })

            val out = mutableListOf<String>()
            var tokensUsed = 0
            for ((skill, stats, _) in ranked) {
                if (out.size >= maxLines) break
                val uses = stats?.uses ?: skill.usageCount
                val successes = stats?.successes ?: skill.successCount
                val pct = if (uses > 0) ((successes.toDouble() / uses) * 100.0).toInt() else 0
                val warn = if (stats?.needsReview == true) " [WARNING: failed recently; verify each step]" else ""
                val line = "- ${skill.name} — ${skill.description.trim().take(100)} (${uses}x/$pct%)$warn"
                val lineTokens = PromptAssembler.approxTokens(line)
                if (tokensUsed + lineTokens > maxTokens) break
                out.add(line)
                tokensUsed += lineTokens
            }
            return out
        }
    }

    fun observeSkills(): Flow<List<SkillEntity>> = database.hermesDao().observeSkills()

    suspend fun ensureSeeded() {
        val existing = database.hermesDao().getEnabledSkills()
        if (existing.isNotEmpty() || database.hermesDao().getSkillByName("evidence-first-research") != null) {
            return
        }
        val now = System.currentTimeMillis()
        starterSkills(now).forEach { database.hermesDao().upsertSkill(it) }
    }

    suspend fun isSkillsEnabled(): Boolean =
        database.storageDao().getSetting(KEY_SKILLS_ENABLED) != "false"

    suspend fun selectRelevantSkills(query: String, limit: Int = 2): List<SkillEntity> {
        if (!isSkillsEnabled()) return emptyList()
        ensureSeeded()
        val enabled = database.hermesDao().getEnabledSkills().filter { it.trusted }
        if (enabled.isEmpty()) return emptyList()

        val tokens = tokenize(query)
        if (tokens.isEmpty()) return enabled.take(limit)

        val scored = enabled.mapNotNull { skill ->
            val tags = runCatching { json.decodeFromString<List<String>>(skill.tagsJson) }.getOrDefault(emptyList())
            val haystack = buildString {
                append(skill.name.replace('-', ' ')).append(' ')
                append(skill.category).append(' ')
                append(skill.description).append(' ')
                append(tags.joinToString(" ")).append(' ')
                append(skill.markdownBody.take(500))
            }
            val skillTokens = tokenize(haystack)
            val overlap = tokens.count { it in skillTokens }
            val nameBoost = if (tokens.any { skill.name.contains(it, ignoreCase = true) }) 3 else 0
            val score = overlap + nameBoost
            if (score > 0) skill to (score * 10 + skill.successCount.coerceAtMost(20)) else null
        }.sortedByDescending { it.second }

        return scored.take(limit).map { it.first }
    }

    suspend fun buildPromptSkillIndex(query: String): List<String> {
        if (!isSkillsEnabled()) return emptyList()
        ensureSeeded()
        val skills = database.hermesDao().getEnabledSkills()
        val statsMap = runCatching { database.v6Dao().getAllSkillStats().associateBy { it.skillId } }.getOrDefault(emptyMap())
        return buildSkillIndex(query, skills, statsMap)
    }

    suspend fun recordSkillUsageByName(skillNames: List<String>, success: Boolean) {
        if (skillNames.isEmpty()) return
        val ids = skillNames.mapNotNull { database.hermesDao().getSkillByName(normalizeName(it))?.id }
        recordSkillUsage(ids, success)
    }

    suspend fun recordSkillUsage(skillIds: List<String>, success: Boolean) {
        if (skillIds.isEmpty()) return
        val now = System.currentTimeMillis()
        for (id in skillIds) {
            val current = database.hermesDao().getSkillById(id) ?: continue
            val newUsage = current.usageCount + 1
            val newSuccess = if (success) current.successCount + 1 else current.successCount
            val failCount = newUsage - newSuccess
            val shouldQuarantine = !success && failCount >= 3 && (newSuccess.toDouble() / newUsage < 0.35)
            database.hermesDao().upsertSkill(
                current.copy(
                    usageCount = newUsage,
                    successCount = newSuccess,
                    enabled = if (shouldQuarantine) false else current.enabled,
                    updatedAt = now
                )
            )
            val prevStats = runCatching { database.v6Dao().getSkillStats(id) }.getOrNull()
            val consecFail = if (success) 0 else (prevStats?.consecutiveFailures ?: 0) + 1
            val needsReview = consecFail >= 2
            runCatching {
                database.v6Dao().upsertSkillStats(
                    com.example.data.room.entity.SkillStatsEntity(
                        skillId = id,
                        uses = (prevStats?.uses ?: 0) + 1,
                        successes = (prevStats?.successes ?: 0) + if (success) 1 else 0,
                        failures = (prevStats?.failures ?: 0) + if (success) 0 else 1,
                        consecutiveFailures = consecFail,
                        lastUsedAt = now,
                        needsReview = needsReview
                    )
                )
            }
            if (shouldQuarantine) {
                operationRecorder?.recordInstant(
                    category = "SKILL",
                    title = "Auto-quarantined failing skill: ${current.name}",
                    detail = "Disabled after $failCount failures (${newSuccess}/$newUsage success rate). Skill catalog stabilized.",
                    status = "WARNING",
                    mirrorToAudit = true
                )
            }
        }
    }

    suspend fun patchSkill(
        name: String,
        find: String,
        replace: String,
        reason: String = "",
        createdBy: String = "AGENT"
    ): Result<SkillEntity> = runCatching {
        val cleanName = normalizeName(name)
        val existing = database.hermesDao().getSkillByName(cleanName)
            ?: throw IllegalArgumentException("Skill '$cleanName' not found.")
        require(find.isNotBlank()) { "find text is required for skill.patch." }
        require(existing.markdownBody.contains(find)) { "Skill '$cleanName' does not contain the target snippet to replace." }
        ThreatScanner.scanText(replace, ThreatScanner.Scope.STRICT)?.let { finding ->
            throw SecurityException("Rejected unsafe skill patch (${finding.patternId}): ${finding.detail}")
        }
        val now = System.currentTimeMillis()
        // Save previous version snapshot for rollback
        database.v6Dao().insertSkillVersion(
            com.example.data.room.entity.SkillVersionEntity(
                skillId = existing.id,
                version = existing.version,
                body = existing.markdownBody,
                changeNote = reason.ifBlank { "Before patch" },
                createdBy = createdBy,
                createdAt = now
            )
        )
        val patchedBody = existing.markdownBody.replaceFirst(find, replace)
        val nextVersion = bumpPatchVersion(existing.version)
        val updated = existing.copy(
            version = nextVersion,
            markdownBody = patchedBody.take(12_000),
            updatedAt = now
        )
        database.hermesDao().upsertSkill(updated)
        updated
    }

    suspend fun rollbackSkill(skillId: String): Result<SkillEntity> = runCatching {
        val existing = database.hermesDao().getSkillById(skillId)
            ?: throw IllegalArgumentException("Skill '$skillId' not found.")
        val latest = database.v6Dao().getLatestSkillVersion(skillId)
            ?: throw IllegalStateException("No prior version recorded for '${existing.name}'.")
        val restored = existing.copy(
            version = latest.version,
            markdownBody = latest.body,
            updatedAt = System.currentTimeMillis()
        )
        database.hermesDao().upsertSkill(restored)
        restored
    }

    private fun bumpPatchVersion(ver: String): String {
        val parts = ver.split(".").mapNotNull { it.toIntOrNull() }
        return if (parts.size == 3) "${parts[0]}.${parts[1]}.${parts[2] + 1}" else "$ver.1"
    }

    suspend fun createOrUpdateSkill(
        name: String,
        description: String,
        category: String = "general",
        markdownBody: String,
        tags: List<String> = emptyList(),
        originTaskId: String? = null
    ): Result<SkillEntity> = runCatching {
        val cleanName = normalizeName(name)
        require(cleanName.isNotBlank()) { "Skill name must contain alphanumeric characters." }
        require(description.isNotBlank()) { "Skill description is required." }
        require(markdownBody.isNotBlank()) { "Skill markdownBody is required." }

        val combined = "$cleanName\n$description\n$markdownBody"
        ThreatScanner.scanText(combined, ThreatScanner.Scope.STRICT)?.let { finding ->
            throw SecurityException("Rejected unsafe skill (${finding.patternId}): ${finding.detail}")
        }

        val now = System.currentTimeMillis()
        val existing = database.hermesDao().getSkillByName(cleanName)
        val mergedTags = (tags + listOf(category)).map { it.trim().lowercase() }.filter { it.isNotBlank() }.distinct()
        val entity = SkillEntity(
            id = existing?.id ?: "skill_${UUID.randomUUID().toString().take(8)}",
            name = cleanName,
            description = description.trim().take(300),
            category = category.trim().lowercase().ifBlank { "general" },
            tagsJson = json.encodeToString(mergedTags),
            version = existing?.version ?: "1.0.0",
            markdownBody = markdownBody.trim().take(12_000),
            originTaskId = existing?.originTaskId ?: originTaskId,
            usageCount = existing?.usageCount ?: 0,
            successCount = existing?.successCount ?: 0,
            enabled = existing?.enabled ?: true,
            trusted = true,
            updatedAt = now
        )
        database.hermesDao().upsertSkill(entity)
        operationRecorder?.recordInstant(
            category = "SKILL",
            taskId = originTaskId,
            title = if (existing == null) "Created skill: ${entity.name}" else "Updated skill: ${entity.name}",
            detail = entity.description,
            status = "SUCCESS"
        )
        entity
    }

    suspend fun toggleSkill(skillId: String, enabled: Boolean) {
        val existing = database.hermesDao().getSkillById(skillId) ?: return
        database.hermesDao().upsertSkill(
            existing.copy(enabled = enabled, updatedAt = System.currentTimeMillis())
        )
    }

    suspend fun deleteSkill(skillId: String) {
        database.hermesDao().deleteSkill(skillId)
    }

    suspend fun maybeExtractSkillAfterTask(
        projectId: String,
        taskId: String,
        taskTitle: String,
        taskDescription: String,
        employee: EmployeeEntity,
        stepsTaken: Int,
        traceEntries: List<ToolCallTraceEntry>,
        finalSummary: String
    ): SkillEntity? {
        if (!isSkillsEnabled()) return null
        if (database.storageDao().getSetting(KEY_AUTO_SKILL_CREATE) == "false") return null
        val successfulTools = traceEntries.filter { it.success }.map { it.tool }.distinct()
        if (traceEntries.size < MIN_TOOL_CALLS_FOR_AUTO_SKILL && stepsTaken < MIN_STEPS_FOR_AUTO_SKILL) {
            return null
        }
        if (successfulTools.isEmpty()) return null

        val derivedName = normalizeName(taskTitle).take(40).ifBlank { "task-workflow-${taskId.take(6)}" }
        val existing = database.hermesDao().getSkillByName(derivedName)
        if (existing != null) return existing

        val category = inferCategory(employee, successfulTools)
        val stepsMarkdown = buildString {
            appendLine("# ${taskTitle.trim()}")
            appendLine()
            appendLine("## When to Use")
            appendLine(taskDescription.trim().take(280))
            appendLine()
            appendLine("## Verified Tool Procedure")
            traceEntries.filter { it.success }.take(8).forEachIndexed { idx, entry ->
                appendLine("${idx + 1}. Call `${entry.tool}` (source: `${entry.source.take(80)}`)")
            }
            appendLine()
            appendLine("## Expected Outcome")
            appendLine(finalSummary.trim().take(240))
        }.trim()

        val result = createOrUpdateSkill(
            name = derivedName,
            description = "Playbook distilled by ${employee.name} for: ${taskTitle.trim().take(120)}",
            category = category,
            markdownBody = stepsMarkdown,
            tags = successfulTools + listOf(employee.departmentId),
            originTaskId = taskId
        )
        val created = result.getOrNull()
        if (created != null) {
            operationRecorder?.recordInstant(
                category = "SKILL",
                projectId = projectId,
                taskId = taskId,
                employeeId = employee.id,
                title = "Auto-learned skill: ${created.name}",
                detail = "Distilled from $stepsTaken steps & ${successfulTools.size} verified tools (${successfulTools.joinToString(", ")})",
                status = "SUCCESS"
            )
        }
        return created
    }

    suspend fun importSkillMarkdown(rawMarkdown: String): Result<SkillEntity> {
        val parsed = parseSkillMarkdown(rawMarkdown)
        return createOrUpdateSkill(
            name = parsed.name,
            description = parsed.description,
            category = parsed.category,
            markdownBody = parsed.markdownBody,
            tags = parsed.tags
        )
    }

    suspend fun importFromZipBytes(zipBytes: ByteArray): List<Result<SkillEntity>> {
        val results = mutableListOf<Result<SkillEntity>>()
        ZipInputStream(ByteArrayInputStream(zipBytes)).use { zis ->
            var entry = zis.nextEntry
            while (entry != null) {
                if (!entry.isDirectory && entry.name.endsWith(".md", ignoreCase = true)) {
                    val content = zis.readBytes().toString(StandardCharsets.UTF_8)
                    results.add(importSkillMarkdown(content))
                }
                zis.closeEntry()
                entry = zis.nextEntry
            }
        }
        return results
    }

    suspend fun exportAllSkillsZip(): ByteArray {
        ensureSeeded()
        val all = database.hermesDao().getEnabledSkills()
        val baos = ByteArrayOutputStream()
        ZipOutputStream(baos).use { zos ->
            for (skill in all) {
                zos.putNextEntry(ZipEntry("skills/${skill.name}/SKILL.md"))
                zos.write(toSkillMarkdown(skill).toByteArray(StandardCharsets.UTF_8))
                zos.closeEntry()
            }
        }
        return baos.toByteArray()
    }

    fun toSkillMarkdown(skill: SkillEntity): String {
        val tags = runCatching { json.decodeFromString<List<String>>(skill.tagsJson) }.getOrDefault(emptyList())
        return buildString {
            appendLine("---")
            appendLine("name: ${skill.name}")
            appendLine("description: ${skill.description}")
            appendLine("category: ${skill.category}")
            appendLine("version: ${skill.version}")
            if (tags.isNotEmpty()) {
                appendLine("tags: [${tags.joinToString(", ")}]")
            }
            appendLine("---")
            appendLine()
            append(skill.markdownBody.trim())
        }
    }

    fun parseSkillMarkdown(raw: String): ParsedSkillManifest {
        val normalized = raw.replace("\r\n", "\n").trim()
        var name = "imported-skill"
        var description = "Imported reusable skill playbook"
        var category = "general"
        var version = "1.0.0"
        val tags = mutableListOf<String>()
        var body = normalized

        if (normalized.startsWith("---\n")) {
            val endIdx = normalized.indexOf("\n---", startIndex = 4)
            if (endIdx > 0) {
                val frontmatter = normalized.substring(4, endIdx)
                body = normalized.substring(endIdx + 4).trim()
                var readingTags = false
                for (line in frontmatter.lines()) {
                    val trimmed = line.trim()
                    if (trimmed.startsWith("- ") && readingTags) {
                        tags.add(trimmed.removePrefix("- ").trim().trim('"', '\''))
                        continue
                    }
                    readingTags = false
                    val colon = trimmed.indexOf(':')
                    if (colon <= 0) continue
                    val key = trimmed.substring(0, colon).trim().lowercase()
                    val value = trimmed.substring(colon + 1).trim().trim('"', '\'')
                    when (key) {
                        "name" -> if (value.isNotBlank()) name = value
                        "description" -> if (value.isNotBlank()) description = value
                        "category" -> if (value.isNotBlank()) category = value
                        "version" -> if (value.isNotBlank()) version = value
                        "tags" -> {
                            if (value.startsWith("[") && value.endsWith("]")) {
                                value.removeSurrounding("[", "]")
                                    .split(',')
                                    .map { it.trim().trim('"', '\'') }
                                    .filter { it.isNotBlank() }
                                    .forEach { tags.add(it) }
                            } else if (value.isBlank()) {
                                readingTags = true
                            } else {
                                tags.add(value)
                            }
                        }
                    }
                }
            }
        }
        return ParsedSkillManifest(
            name = normalizeName(name),
            description = description,
            category = category,
            tags = tags.distinct(),
            version = version,
            markdownBody = body.ifBlank { "# $name\n$description" }
        )
    }

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? {
        return when (toolName) {
            RoleToolCatalog.SKILL_LIST -> {
                ensureSeeded()
                val categoryFilter = args.str("category")
                val skills = database.hermesDao().getEnabledSkills().filter {
                    categoryFilter.isBlank() || it.category.equals(categoryFilter, ignoreCase = true)
                }
                val text = if (skills.isEmpty()) {
                    "No skills available for category '$categoryFilter'."
                } else {
                    skills.joinToString("\n") {
                        "- ${it.name} [${it.category}] (used ${it.usageCount}x): ${it.description}"
                    }
                }
                ToolExecutionOutcome("skills://catalog", text, true)
            }

            RoleToolCatalog.SKILL_READ, RoleToolCatalog.SKILL_VIEW -> {
                ensureSeeded()
                val name = normalizeName(args.str("name"))
                val skill = database.hermesDao().getSkillByName(name)
                    ?: return ToolExecutionOutcome("skills://$name", "Skill '$name' not found.", false)
                val stats = runCatching { database.v6Dao().getSkillStats(skill.id) }.getOrNull()
                val warningBanner = if (stats?.needsReview == true) {
                    "WARNING: This skill failed recently (${stats.consecutiveFailures} consecutive failures); verify each step carefully.\n\n"
                } else ""
                operationRecorder?.recordInstant(
                    category = "SKILL",
                    projectId = projectId,
                    taskId = taskId,
                    employeeId = employee.id,
                    title = "${employee.name} loaded skill: ${skill.name}",
                    detail = skill.description,
                    status = "SUCCESS"
                )
                ToolExecutionOutcome("skills://${skill.name}", warningBanner + toSkillMarkdown(skill), true)
            }

            RoleToolCatalog.SKILL_PATCH -> {
                val name = args.str("name")
                val find = args.str("find")
                val replace = args.str("replace")
                val reason = args.str("reason")
                val res = patchSkill(name, find, replace, reason, createdBy = "AGENT")
                if (res.isSuccess) {
                    val saved = res.getOrThrow()
                    ToolExecutionOutcome("skills://${saved.name}", "Patched '${saved.name}' -> v${saved.version}. Previous version saved for rollback.", true)
                } else {
                    ToolExecutionOutcome("skills://$name", "Patch rejected: ${res.exceptionOrNull()?.message}", false)
                }
            }

            RoleToolCatalog.SKILL_CREATE -> {
                val name = args.str("name")
                val desc = args.str("description").ifBlank { "Playbook by ${employee.name}" }
                val cat = args.str("category").ifBlank { inferCategory(employee, emptyList()) }
                val body = args.str("markdown_body").ifBlank { args.str("body") }
                val res = createOrUpdateSkill(name, desc, cat, body, originTaskId = taskId)
                if (res.isSuccess) {
                    val saved = res.getOrThrow()
                    ToolExecutionOutcome("skills://${saved.name}", "Created SKILL.md '${saved.name}' v${saved.version}.", true)
                } else {
                    ToolExecutionOutcome("skills://$name", "Create rejected: ${res.exceptionOrNull()?.message}", false)
                }
            }

            RoleToolCatalog.SKILL_MANAGE -> {
                val action = args.str("action").lowercase().ifBlank { "create" }
                val name = args.str("name")
                when (action) {
                    "toggle" -> {
                        val existing = database.hermesDao().getSkillByName(normalizeName(name))
                            ?: return ToolExecutionOutcome("skills://$name", "Skill '$name' not found.", false)
                        toggleSkill(existing.id, !existing.enabled)
                        ToolExecutionOutcome("skills://${existing.name}", "Toggled '${existing.name}' -> enabled=${!existing.enabled}", true)
                    }
                    "patch" -> {
                        val find = args.str("find")
                        val replace = args.str("replace")
                        if (find.isNotBlank()) {
                            val res = patchSkill(name, find, replace, args.str("reason"), "AGENT")
                            if (res.isSuccess) {
                                val saved = res.getOrThrow()
                                ToolExecutionOutcome("skills://${saved.name}", "Patched '${saved.name}' -> v${saved.version}.", true)
                            } else {
                                ToolExecutionOutcome("skills://$name", "Patch failed: ${res.exceptionOrNull()?.message}", false)
                            }
                        } else {
                            val desc = args.str("description").ifBlank { "Playbook by ${employee.name}" }
                            val cat = args.str("category").ifBlank { inferCategory(employee, emptyList()) }
                            val body = args.str("markdown_body")
                            val res = createOrUpdateSkill(name, desc, cat, body, originTaskId = taskId)
                            if (res.isSuccess) {
                                val saved = res.getOrThrow()
                                ToolExecutionOutcome("skills://${saved.name}", "Saved SKILL.md '${saved.name}' (${saved.category}).", true)
                            } else {
                                ToolExecutionOutcome("skills://$name", "Failed to save skill: ${res.exceptionOrNull()?.message}", false)
                            }
                        }
                    }
                    "create" -> {
                        val desc = args.str("description").ifBlank { "Playbook by ${employee.name}" }
                        val cat = args.str("category").ifBlank { inferCategory(employee, emptyList()) }
                        val body = args.str("markdown_body")
                        val res = createOrUpdateSkill(name, desc, cat, body, originTaskId = taskId)
                        if (res.isSuccess) {
                            val saved = res.getOrThrow()
                            ToolExecutionOutcome("skills://${saved.name}", "Saved SKILL.md '${saved.name}' (${saved.category}).", true)
                        } else {
                            ToolExecutionOutcome("skills://$name", "Failed to save skill: ${res.exceptionOrNull()?.message}", false)
                        }
                    }
                    else -> ToolExecutionOutcome("skills", "Unsupported skill.manage action '$action'.", false)
                }
            }

            else -> null
        }
    }

    private fun normalizeName(raw: String): String =
        raw.trim().lowercase()
            .replace(' ', '-')
            .replace('_', '-')
            .replace(NAME_SANITIZE_REGEX, "")
            .trim('-')

    private fun tokenize(text: String): Set<String> =
        text.lowercase()
            .split(Regex("[^\\p{L}\\p{N}]+"))
            .filter { it.length >= 3 }
            .toSet()

    private fun inferCategory(employee: EmployeeEntity, tools: List<String>): String = when {
        tools.any { it.startsWith("calc.") } || employee.departmentId.contains("fin", ignoreCase = true) -> "finance"
        tools.any { it.startsWith("file.patch") || it.startsWith("termux.") } || employee.departmentId.contains("tech", ignoreCase = true) -> "engineering"
        tools.any { it.startsWith("web.") } -> "research"
        else -> "operations"
    }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content?.trim().orEmpty()

    private fun starterSkills(now: Long): List<SkillEntity> = listOf(
        SkillEntity(
            id = "skill_starter_pdf",
            name = "rapid-pdf-production",
            description = "Generate complete verified multi-page PDF documents in a single direct step.",
            category = "operations",
            tagsJson = """["pdf","document","report","file.write","rich_file"]""",
            version = "1.1.0",
            markdownBody = """
                # Rapid PDF Document Production
                ## Executable Tool Pattern
                Generate the PDF artifact directly in Step 1 using `file.write`:
                ```json
                {
                  "path": "deliverables/report.pdf",
                  "format": "pdf",
                  "content": "# Executive Title\n\n## Section 1: Findings\nDetailed verified analysis.\n\n## Section 2: Action Plan\n- Key action 1\n- Key action 2"
                }
                ```
                Verify creation via return version number. Do not waste turns on preliminary questions.
            """.trimIndent(),
            enabled = true,
            trusted = true,
            updatedAt = now
        ),
        SkillEntity(
            id = "skill_starter_research",
            name = "evidence-first-research",
            description = "Verify claims via live search/read tools with real URL citations.",
            category = "research",
            tagsJson = """["research","web","verification","facts"]""",
            version = "1.0.0",
            markdownBody = """
                # Evidence-First Research
                ## Verified Tool Pattern
                1. Call `web.search` with explicit technical query:
                ```json
                {"query": "exact technical term site:github.com OR documentation", "max_results": 5}
                ```
                2. Call `web.read` on top matching URL:
                ```json
                {"url": "https://example.com/verified-source"}
                ```
                3. Record exact verified quotes in **Evidence and Sources**.
            """.trimIndent(),
            enabled = true,
            trusted = true,
            updatedAt = now
        ),
        SkillEntity(
            id = "skill_starter_finance",
            name = "financial-audit-calc",
            description = "Run deterministic financial ratios, sums, and CSV aggregations using exp4j tools.",
            category = "finance",
            tagsJson = """["finance","budget","revenue","roi","calc","spreadsheet","csv","xlsx"]""",
            version = "1.0.0",
            markdownBody = """
                # Financial Audit & Deterministic Modeling
                ## Executable Tool Invocations
                1. Compute ratios accurately via `calc.eval`:
                ```json
                {"expression": "(1250000 - 820000) / 1250000 * 100"}
                ```
                2. Run group aggregations via `calc.stats`:
                ```json
                {"operation": "group_sum", "csv": "dept,spend\neng,500\nops,300", "group_column": "dept", "value_column": "spend"}
                ```
            """.trimIndent(),
            enabled = true,
            trusted = true,
            updatedAt = now
        ),
        SkillEntity(
            id = "skill_starter_eng",
            name = "android-kotlin-solver",
            description = "Diagnose code errors, search codebase, and apply verified file patches with self-healing.",
            category = "engineering",
            tagsJson = """["code","kotlin","android","patch","debug","solver"]""",
            version = "1.1.0",
            markdownBody = """
                # Android Kotlin Solver & Self-Debugger
                ## Executable Procedure
                1. Search error pattern: `file.search` with query="exceptionName".
                2. Apply targeted patch:
                ```json
                {
                  "path": "src/App.kt",
                  "search_block": "oldCode();",
                  "replace_block": "try { oldCode(); } catch (e: Exception) { fallback(); }"
                }
                ```
                3. Test via internal terminal `termux.exec`: `{"command": "echo 'verified fix'"}`.
            """.trimIndent(),
            enabled = true,
            trusted = true,
            updatedAt = now
        ),
        SkillEntity(
            id = "skill_starter_terminal",
            name = "terminal-shell-pipeline",
            description = "Execute shell commands, directory automation, and file processing via internal terminal.",
            category = "engineering",
            tagsJson = """["terminal","shell","bash","cli","automation"]""",
            version = "1.0.0",
            markdownBody = """
                # Terminal Shell Pipeline
                ## Executable Commands
                Call `termux.exec` with real shell pipeline:
                ```json
                {"command": "ls -la && echo 'Status: OK'"}
                ```
                Diagnose outputs and format final answer cleanly.
            """.trimIndent(),
            enabled = true,
            trusted = true,
            updatedAt = now
        )
    )
}
