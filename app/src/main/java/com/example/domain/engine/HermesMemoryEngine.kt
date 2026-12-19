// Ported/adapted from NousResearch/hermes-agent tools/memory_tool_store.py, agent/memory_manager.py,
// and tools/session_search_tool.py (commit e84079c39520fd83a678a41cbeaab2c01dc4c114)
package com.example.domain.engine

import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.LearnedAdaptationRuleEntity
import com.example.data.security.ThreatScanner
import com.example.data.tools.HermesToolExtension
import com.example.domain.models.RoleToolCatalog
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonPrimitive
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

fun interface SessionRecallSummariser {
    suspend fun summarise(query: String, snippets: List<String>): String?
}

@Serializable
data class CuratedStorePayload(
    val entries: List<String> = emptyList()
)

data class HermesMemorySnapshot(
    val memoryEntries: List<String>,
    val userProfileEntries: List<String>
) {
    fun formatMemoryBlock(): String = if (memoryEntries.isEmpty()) "" else {
        "CURATED WORKSPACE MEMORY:\n" + memoryEntries.joinToString("\n") { "- $it" }
    }

    fun formatUserProfileBlock(): String = if (userProfileEntries.isEmpty()) "" else {
        "CHAIRMAN / USER PROFILE:\n" + userProfileEntries.joinToString("\n") { "- $it" }
    }
}

/**
 * Hermes Curated Memory + User Modeling + FTS4 Session Search unified directly into
 * AI Company's LearningDao (`learned_adaptation_rules` — single learning store, no duplicate tables).
 */
class HermesMemoryEngine(
    private val database: AppDatabase,
    private val continuousLearningEngine: ContinuousLearningEngine,
    private val operationRecorder: OperationEventRecorder? = null
) : HermesToolExtension {

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }
    private val recallSummaryCache = ConcurrentHashMap<Int, String>()

    companion object {
        const val RULE_ID_MEMORY = "hermes_curated_memory"
        const val RULE_ID_USER = "hermes_user_profile"
        const val RULE_TYPE_MEMORY = "HERMES_MEMORY"
        const val RULE_TYPE_USER = "HERMES_USER_PROFILE"
        const val MEMORY_CHAR_CAP = 2_200
        const val USER_CHAR_CAP = 1_400
        const val KEY_MEMORY_NUDGE_ENABLED = "hermes_memory_nudge"
        const val KEY_SESSION_RECALL_ENABLED = "session_recall_enabled"
        const val NUDGE_STATE_KEY_MEMORY = "hermes_memory_nudge_tasks"
        const val NUDGE_CADENCE_TASKS = 3
        const val ENTRY_DELIMITER = " § "
    }

    suspend fun getSnapshot(): HermesMemorySnapshot {
        val memEntries = readEntries(RULE_ID_MEMORY)
        val userEntries = readEntries(RULE_ID_USER)
        return HermesMemorySnapshot(memEntries, userEntries)
    }

    suspend fun applyMutation(
        target: String,
        action: String,
        content: String,
        oldText: String = "",
        actorEmployeeId: String = "hermes_brain"
    ): Result<String> = runCatching {
        val normTarget = target.trim().lowercase()
        require(normTarget == "memory" || normTarget == "user") {
            "Target must be 'memory' or 'user'."
        }
        val normAction = action.trim().lowercase()
        val ruleId = if (normTarget == "user") RULE_ID_USER else RULE_ID_MEMORY
        val ruleType = if (normTarget == "user") RULE_TYPE_USER else RULE_TYPE_MEMORY
        val charCap = if (normTarget == "user") USER_CHAR_CAP else MEMORY_CHAR_CAP

        if (normAction != "remove") {
            require(content.isNotBlank()) { "Content is required for $normAction." }
            ThreatScanner.scanText(content, ThreatScanner.Scope.STRICT)?.let { finding ->
                throw SecurityException("Rejected unsafe memory write (${finding.patternId}): ${finding.detail}")
            }
        }

        val current = readEntries(ruleId).toMutableList()
        val cleanContent = content.replace("§", "/").trim()

        when (normAction) {
            "add" -> {
                if (current.any { it.equals(cleanContent, ignoreCase = true) }) {
                    return@runCatching "Entry already present in ${normTarget.uppercase()}."
                }
                val candidateList = current + cleanContent
                val totalChars = candidateList.joinToString(ENTRY_DELIMITER).length
                require(totalChars <= charCap) {
                    "${normTarget.uppercase()} capacity limit exceeded ($totalChars / $charCap chars). Remove or replace an older entry first."
                }
                current.add(cleanContent)
            }

            "replace" -> {
                require(oldText.isNotBlank()) { "old_text is required for replace." }
                val matches = current.indices.filter { current[it].contains(oldText, ignoreCase = true) }
                require(matches.isNotEmpty()) { "No ${normTarget.uppercase()} entry matched '$oldText'." }
                require(matches.size == 1) { "Multiple entries matched '$oldText'; provide a more specific substring." }
                current[matches.first()] = cleanContent
                val totalChars = current.joinToString(ENTRY_DELIMITER).length
                require(totalChars <= charCap) {
                    "${normTarget.uppercase()} capacity limit exceeded ($totalChars / $charCap chars)."
                }
            }

            "remove" -> {
                val needle = oldText.ifBlank { content }
                require(needle.isNotBlank()) { "Provide old_text or content substring to remove." }
                val removed = current.removeAll { it.contains(needle, ignoreCase = true) }
                require(removed) { "No ${normTarget.uppercase()} entry matched '$needle'." }
            }

            else -> throw IllegalArgumentException("Unsupported memory action '$action' (use add, replace, or remove).")
        }

        val now = System.currentTimeMillis()
        val payloadJson = json.encodeToString(CuratedStorePayload(current))
        val existing = database.learningDao().getRule(ruleId)
        database.learningDao().upsertRule(
            LearnedAdaptationRuleEntity(
                id = ruleId,
                scopeKey = "workspace_default",
                ruleType = ruleType,
                ruleKey = normTarget,
                ruleValueJson = payloadJson,
                observationCount = (existing?.observationCount ?: 0) + 1,
                confidence = 0.95,
                enabled = true,
                updatedAt = now
            )
        )
        if (normTarget == "user" && normAction != "remove") {
            continuousLearningEngine.recordUserPreference(
                key = "chairman_profile_${current.size}",
                preferenceValue = cleanContent
            )
        }
        operationRecorder?.recordInstant(
            category = "MEMORY",
            employeeId = actorEmployeeId,
            title = "Memory ${normAction}: ${normTarget.uppercase()}",
            detail = cleanContent.ifBlank { oldText }.take(240),
            status = "SUCCESS"
        )
        "${normTarget.uppercase()} updated (${current.size} entries, ${current.joinToString(ENTRY_DELIMITER).length}/$charCap chars)."
    }

    /**
     * Periodic reflection nudge inspired by Hermes memory_manager: after N completed tasks,
     * captures concise non-secret operational lessons into MEMORY.
     */
    suspend fun onTaskCompletedNudge(
        projectId: String,
        taskId: String,
        taskTitle: String,
        employee: EmployeeEntity,
        summary: String,
        projectLanguage: String
    ) {
        if (database.storageDao().getSetting(KEY_MEMORY_NUDGE_ENABLED) == "false") return

        // Always sync Chairman preferred language if explicitly set on recent project
        if (projectLanguage.isNotBlank()) {
            val userEntries = readEntries(RULE_ID_USER)
            val langMarker = "Preferred project language: $projectLanguage"
            if (userEntries.none { it.contains("Preferred project language", ignoreCase = true) }) {
                applyMutation("user", "add", langMarker, actorEmployeeId = employee.id)
            }
        }

        val dao = database.v6Dao()
        val prev = dao.getNudgeState(NUDGE_STATE_KEY_MEMORY)?.counter ?: 0
        val count = prev + 1
        dao.upsertNudgeState(
            com.example.data.room.entity.NudgeStateEntity(
                key = NUDGE_STATE_KEY_MEMORY,
                counter = count,
                lastAt = System.currentTimeMillis()
            )
        )
        if (count % NUDGE_CADENCE_TASKS != 0 && count > 1) return

        val lesson = "[${employee.departmentId}] ${taskTitle.take(60)}: ${summary.lineSequence().firstOrNull().orEmpty().take(120)}"
        val existingMem = readEntries(RULE_ID_MEMORY)
        if (existingMem.joinToString(ENTRY_DELIMITER).length + lesson.length + 10 <= MEMORY_CHAR_CAP) {
            applyMutation("memory", "add", lesson, actorEmployeeId = employee.id)
        }
    }

    suspend fun indexSessionEntry(
        runId: String,
        kind: String, // MESSAGE | SUMMARY
        title: String,
        content: String,
        createdAtMs: Long = System.currentTimeMillis()
    ) {
        if (content.isBlank()) return
        val iso = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).format(Date(createdAtMs))
        runCatching {
            database.v6Dao().insertSessionFts(
                com.example.data.room.entity.SessionFtsEntity(
                    runId = runId,
                    kind = kind,
                    title = title.take(120),
                    content = content.take(4_000),
                    createdAtIso = iso
                )
            )
        }
    }

    suspend fun searchSessionRecall(
        query: String,
        limit: Int = 5,
        summariser: SessionRecallSummariser? = null,
        lowCostMode: Boolean = false
    ): String {
        val cleanQuery = sanitizeFtsQuery(query)
        if (cleanQuery.isBlank()) return "Provide specific search terms for session.search."
        val v6Hits = runCatching { database.v6Dao().searchSessionFts(cleanQuery, limit) }.getOrDefault(emptyList())
        if (v6Hits.isEmpty()) return searchSessions(query, limit)

        val snippets = v6Hits.map { "[${it.kind}] ${it.title} (${it.createdAtIso.take(10)}): ${it.content.replace("\n", " ").take(240)}" }
        val cacheKey = "${query.trim().lowercase()}|${snippets.joinToString("|")}".hashCode()
        val focusedSummary = recallSummaryCache[cacheKey] ?: if (summariser != null && !lowCostMode) {
            val generated = runCatching { summariser.summarise(query, snippets) }.getOrNull()?.trim()
            if (!generated.isNullOrBlank()) {
                val capped = generated.split(Regex("\\s+")).take(150).joinToString(" ")
                recallSummaryCache[cacheKey] = capped
                capped
            } else null
        } else null

        return buildString {
            appendLine("Session recall for \"$query\" (${v6Hits.size} match(es)):")
            if (!focusedSummary.isNullOrBlank()) {
                appendLine("Summary: $focusedSummary")
                appendLine()
            }
            snippets.forEach { appendLine("- $it") }
        }.trim()
    }

    suspend fun buildRecallBlockIfStrongMatch(taskText: String, minHits: Int = 1): String {
        if (database.storageDao().getSetting(KEY_SESSION_RECALL_ENABLED) == "false") return ""
        val cleanQuery = sanitizeFtsQuery(taskText.take(140))
        if (cleanQuery.isBlank()) return ""
        val hits = runCatching { database.v6Dao().searchSessionFts(cleanQuery, 3) }.getOrDefault(emptyList())
        if (hits.size < minHits) return ""
        return hits.joinToString("\n") {
            "- [${it.kind}] ${it.title}: ${it.content.replace("\n", " ").take(180)}"
        }
    }

    suspend fun forgetAbout(needle: String): Int {
        val clean = needle.trim()
        if (clean.isBlank()) return 0
        var removedCount = 0
        for ((ruleId, ruleType, normTarget) in listOf(
            Triple(RULE_ID_MEMORY, RULE_TYPE_MEMORY, "memory"),
            Triple(RULE_ID_USER, RULE_TYPE_USER, "user")
        )) {
            val cur = readEntries(ruleId).toMutableList()
            val before = cur.size
            cur.removeAll { it.contains(clean, ignoreCase = true) }
            val diff = before - cur.size
            if (diff > 0) {
                removedCount += diff
                database.learningDao().upsertRule(
                    LearnedAdaptationRuleEntity(
                        id = ruleId,
                        scopeKey = "workspace_default",
                        ruleType = ruleType,
                        ruleKey = normTarget,
                        ruleValueJson = json.encodeToString(CuratedStorePayload(cur)),
                        observationCount = cur.size,
                        confidence = 0.95,
                        enabled = true,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
        return removedCount
    }

    /**
     * FTS4 Session Search across MessageEntity + past ProjectEntity requests/deliveries.
     * Filters out noisy internal envelopes & demotes automated cron messages unless matched directly.
     */
    suspend fun searchSessions(query: String, limit: Int = 8): String {
        val cleanQuery = sanitizeFtsQuery(query)
        if (cleanQuery.isBlank()) {
            return "Provide specific search terms for session.search."
        }

        val ftsMessages = runCatching {
            database.hermesDao().searchSessionMessagesFts(cleanQuery, limit * 3)
        }.getOrDefault(emptyList())

        val projects = database.projectDao().observeProjects().first()
        val projById = projects.associateBy { it.id }

        val cleanedHits = ftsMessages.filter { msg ->
            !msg.content.contains("<tool_result untrusted=\"true\"") &&
                msg.content.isNotBlank()
        }

        val terms = query.lowercase().split(Regex("\\s+")).filter { it.length >= 2 }
        val matchingProjects = projects.filter { proj ->
            val hay = "${proj.title} ${proj.request} ${proj.briefJson.orEmpty()}".lowercase()
            terms.any { hay.contains(it) }
        }

        if (cleanedHits.isEmpty() && matchingProjects.isEmpty()) {
            return "No past sessions or project messages matched '$query'."
        }

        val fmt = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
        val out = StringBuilder()
        out.appendLine("Session search summary for \"$query\":")

        if (matchingProjects.isNotEmpty()) {
            out.appendLine()
            out.appendLine("Matching Projects (${matchingProjects.size.coerceAtMost(limit)}):")
            matchingProjects.take(limit).forEach { proj ->
                out.appendLine("- [${proj.status}] ${proj.title} (${fmt.format(Date(proj.createdAt))}): ${proj.request.take(180)}")
            }
        }

        if (cleanedHits.isNotEmpty()) {
            val grouped = cleanedHits.groupBy { it.scopeId }
            out.appendLine()
            out.appendLine("Conversation Highlights (${cleanedHits.size.coerceAtMost(limit)}):")
            grouped.entries.take(limit).forEach { (scopeId, msgs) ->
                val projTitle = projById[scopeId]?.title ?: scopeId
                val latest = msgs.maxByOrNull { it.createdAt } ?: msgs.first()
                out.appendLine("- Session '$projTitle' [${latest.scope}] by ${latest.authorId} (${fmt.format(Date(latest.createdAt))}):")
                msgs.take(2).forEach { m ->
                    out.appendLine("  > ${m.content.replace("\n", " ").take(240)}")
                }
            }
        }

        return out.toString().trim()
    }

    override suspend fun handleTool(
        projectId: String,
        taskId: String,
        employee: EmployeeEntity,
        toolName: String,
        args: JsonObject
    ): ToolExecutionOutcome? {
        return when (toolName) {
            RoleToolCatalog.MEMORY_READ -> {
                val target = args.str("target").lowercase().ifBlank { "all" }
                val snap = getSnapshot()
                val text = when (target) {
                    "memory" -> snap.formatMemoryBlock().ifBlank { "MEMORY is empty." }
                    "user" -> snap.formatUserProfileBlock().ifBlank { "USER profile is empty." }
                    else -> buildString {
                        appendLine(snap.formatMemoryBlock().ifBlank { "MEMORY is empty." })
                        appendLine()
                        append(snap.formatUserProfileBlock().ifBlank { "USER profile is empty." })
                    }.trim()
                }
                ToolExecutionOutcome("memory://$target", text, true)
            }

            RoleToolCatalog.MEMORY_WRITE -> {
                val action = args.str("action")
                val target = args.str("target")
                val content = args.str("content")
                val oldText = args.str("old_text")
                val res = applyMutation(target, action, content, oldText, employee.id)
                if (res.isSuccess) {
                    ToolExecutionOutcome("memory://$target", res.getOrThrow(), true)
                } else {
                    ToolExecutionOutcome("memory://$target", "Memory write rejected: ${res.exceptionOrNull()?.message}", false)
                }
            }

            RoleToolCatalog.SESSION_SEARCH -> {
                val query = args.str("query")
                val limit = args["limit"]?.jsonPrimitive?.intOrNull ?: 5
                val summary = searchSessionRecall(query, limit)
                operationRecorder?.recordInstant(
                    category = "MEMORY",
                    projectId = projectId,
                    taskId = taskId,
                    employeeId = employee.id,
                    title = "${employee.name} searched past sessions",
                    detail = "query='$query'",
                    status = "SUCCESS"
                )
                ToolExecutionOutcome("sessions://fts4", summary, true)
            }

            else -> null
        }
    }

    private suspend fun readEntries(ruleId: String): List<String> {
        val rule = database.learningDao().getRule(ruleId) ?: return emptyList()
        return runCatching {
            json.decodeFromString<CuratedStorePayload>(rule.ruleValueJson).entries
        }.getOrDefault(emptyList())
    }

    private fun sanitizeFtsQuery(raw: String): String =
        raw.trim()
            .replace(Regex("[^\\p{L}\\p{N}\\s_]"), " ")
            .trim()
            .split(Regex("\\s+"))
            .filter { it.length >= 2 }
            .joinToString(" OR ") { "$it*" }

    private fun JsonObject.str(key: String): String =
        this[key]?.jsonPrimitive?.content?.trim().orEmpty()
}
