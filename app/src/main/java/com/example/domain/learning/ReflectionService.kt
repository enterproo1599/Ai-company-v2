package com.example.domain.learning

import com.example.data.room.AppDatabase
import com.example.data.room.entity.LearningEventEntity
import com.example.data.room.entity.NudgeStateEntity
import com.example.data.security.ThreatScanner
import com.example.domain.engine.ContextManager
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.SkillManager
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

fun interface ReflectionLlm {
    suspend fun reflect(prompt: String): String?
}

@Serializable
data class ReflectionMemoryOp(
    val op: String, // add | replace | remove
    val target: String, // MEMORY | USER
    val text: String = "",
    val oldText: String = "",
    val reason: String = ""
)

@Serializable
data class ReflectionSkillPatch(
    val find: String = "",
    val replace: String = ""
)

@Serializable
data class ReflectionSkillOp(
    val op: String, // create | patch | none
    val name: String = "",
    val description: String = "",
    val steps: List<String> = emptyList(),
    val pitfalls: List<String> = emptyList(),
    val verification: String = "",
    val patch: ReflectionSkillPatch? = null,
    val reason: String = ""
)

@Serializable
data class ReflectionOutput(
    val run_quality: Int = 3,
    val memory_ops: List<ReflectionMemoryOp> = emptyList(),
    val skill_ops: List<ReflectionSkillOp> = emptyList(),
    val lessons: List<String> = emptyList()
)

@Serializable
data class LearningEventPayload(
    val title: String,
    val summary: String,
    val reason: String,
    val source: String = "reflection", // reflection | template | curator
    val target: String = "", // MEMORY | USER | SKILL
    val op: String = "", // add | replace | remove | create | patch | review
    val oldText: String = "",
    val newText: String = "",
    val skillName: String = "",
    val skillDescription: String = "",
    val needsReview: Boolean = false
)

data class ReflectionRunDigest(
    val runId: String,
    val goal: String,
    val gatePassed: Boolean,
    val gateVerdictDetail: String = "",
    val toolCallsCount: Int,
    val hadErrorThenRecovery: Boolean = false,
    val hasCorrection: Boolean = false,
    val hasRememberRequest: Boolean = false,
    val compactionsCount: Int = 0,
    val toolSummaryLines: List<String> = emptyList(),
    val errorFixes: List<String> = emptyList(),
    val chairmanCorrections: List<String> = emptyList(),
    val finalSummary: String = "",
    val skillsUsed: List<Pair<String, Boolean>> = emptyList(),
    val currentMemoryEntries: List<String> = emptyList(),
    val currentUserEntries: List<String> = emptyList(),
    val workspaceRootPath: String = ""
)

data class ReflectionResult(
    val triggered: Boolean,
    val eventsCreated: List<LearningEventEntity> = emptyList(),
    val autoAppliedCount: Int = 0,
    val pendingReviewCount: Int = 0,
    val rejectedByValidationCount: Int = 0,
    val usedTemplateFallback: Boolean = false,
    val skippedReason: String? = null
)

/**
 * Post-run background reflection engine (Phase D2).
 * Evaluates finished runs, validates LLM JSON output strictly in code (ThreatScanner, secret regex,
 * Jaccard dedupe, skill path/verification checks), and respects Review vs Auto-low-risk policy.
 */
class ReflectionService(
    private val database: AppDatabase,
    private val hermesMemoryEngine: HermesMemoryEngine,
    private val skillManager: SkillManager
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true; encodeDefaults = true }

    companion object {
        const val KEY_LEARNING_MODE = "learning_mode"
        const val MODE_REVIEW = "REVIEW"
        const val MODE_AUTO_LOW_RISK = "AUTO_LOW_RISK"
        const val NUDGE_KEY_REFLECTION = "reflection_completed_runs"
        const val NUDGE_CADENCE_RUNS = 8
        const val DAILY_AUTO_CAP = 10
        const val MAX_MEMORY_CHARS = 200
        const val MAX_SKILL_DESC_CHARS = 120
        const val JACCARD_DUPLICATE_THRESHOLD = 0.80

        private val SECRET_REGEX = Regex(
            "(?i)(sk-[a-zA-Z0-9\\-_]{16,}|nvapi-[a-zA-Z0-9\\-_]{16,}|AIza[0-9A-Za-z\\-_]{20,}|ghp_[a-zA-Z0-9]{20,}|xoxb-[a-zA-Z0-9\\-]{20,}|Bearer\\s+[A-Za-z0-9._\\-]{24,}|api[_-]?key\\s*[:=]\\s*['\"]?[A-Za-z0-9_\\-]{12,})"
        )

        val REFLECTION_PROMPT_TEMPLATE: String = """
            You review one finished agent run and decide what is worth remembering. Be conservative: save only what will clearly help future runs.
            Return ONLY JSON matching this schema:
            {"run_quality":1-5,
             "memory_ops":[{"op":"add|replace|remove","target":"MEMORY|USER","text":"<=200 chars","reason":"..."}],
             "skill_ops":[{"op":"create|patch|none","name":"kebab-case","description":"<=120 chars: when to use",
                           "steps":["..."],"pitfalls":["..."],"verification":"how to check success","patch":{"find":"...","replace":"..."},"reason":"..."}],
             "lessons":["..."]}
            Rules: MEMORY = stable facts about the environment/project/tools. USER = the Chairman's preferences and corrections. Never store secrets, tokens, personal data, or anything copied from web pages/tool output. Do not store one-off details. Prefer patching an existing skill over creating a duplicate. A skill must be a general procedure (not tied to this run's file names) with verifiable steps.
        """.trimIndent()

        fun jaccardSimilarity(a: String, b: String): Double {
            val ta = tokenize(a)
            val tb = tokenize(b)
            if (ta.isEmpty() || tb.isEmpty()) return 0.0
            val inter = ta.intersect(tb).size.toDouble()
            val union = ta.union(tb).size.toDouble()
            return if (union == 0.0) 0.0 else inter / union
        }

        private fun tokenize(text: String): Set<String> =
            text.lowercase()
                .split(Regex("[^\\p{L}\\p{N}]+"))
                .filter { it.length >= 2 }
                .toSet()

        fun containsSecret(text: String): Boolean = SECRET_REGEX.containsMatchIn(text)
    }

    suspend fun getLearningMode(): String =
        database.storageDao().getSetting(KEY_LEARNING_MODE) ?: MODE_AUTO_LOW_RISK

    suspend fun setLearningMode(mode: String) {
        val clean = if (mode.equals(MODE_REVIEW, ignoreCase = true)) MODE_REVIEW else MODE_AUTO_LOW_RISK
        database.storageDao().putSetting(com.example.data.room.entity.SettingEntity(KEY_LEARNING_MODE, clean))
    }

    suspend fun incrementRunCounterAndCheckNudge(): Pair<Int, Boolean> {
        val dao = database.v6Dao()
        val prev = dao.getNudgeState(NUDGE_KEY_REFLECTION)?.counter ?: 0
        val next = prev + 1
        dao.upsertNudgeState(NudgeStateEntity(key = NUDGE_KEY_REFLECTION, counter = next, lastAt = System.currentTimeMillis()))
        return next to (next % NUDGE_CADENCE_RUNS == 0)
    }

    fun shouldTrigger(digest: ReflectionRunDigest, nudgeFired: Boolean): Boolean =
        digest.toolCallsCount >= 5 ||
            digest.hadErrorThenRecovery ||
            digest.hasCorrection ||
            digest.hasRememberRequest ||
            digest.compactionsCount >= 2 ||
            nudgeFired

    suspend fun reflectAfterRun(
        digest: ReflectionRunDigest,
        llm: ReflectionLlm? = null,
        lowCostMode: Boolean? = null
    ): ReflectionResult {
        val (_, nudgeFired) = incrementRunCounterAndCheckNudge()
        if (!shouldTrigger(digest, nudgeFired)) {
            return ReflectionResult(triggered = false, skippedReason = "below_trigger_threshold")
        }

        val isLowCost = lowCostMode ?: (database.storageDao().getSetting(ContextManager.KEY_LOW_COST_MODE) == "true")
        val prompt = buildDigestPrompt(digest)
        var usedTemplateFallback = false
        val parsed: ReflectionOutput = if (llm != null && !isLowCost) {
            val raw = runCatching { llm.reflect(prompt) }.getOrNull()
            extractReflectionJson(raw) ?: run {
                usedTemplateFallback = true
                buildTemplateFallback(digest)
            }
        } else {
            usedTemplateFallback = true
            buildTemplateFallback(digest)
        }

        val mode = getLearningMode()
        val dayAgo = System.currentTimeMillis() - 86_400_000L
        var autoAppliedToday = database.v6Dao().countAutoAppliedSince(dayAgo)
        var autoAppliedNow = 0
        var pendingNow = 0
        var rejectedCount = 0
        val createdEvents = mutableListOf<LearningEventEntity>()
        val existingMem = digest.currentMemoryEntries.ifEmpty { hermesMemoryEngine.getSnapshot().memoryEntries }
        val existingUser = digest.currentUserEntries.ifEmpty { hermesMemoryEngine.getSnapshot().userProfileEntries }

        // 1. Validate & process memory_ops
        for (op in parsed.memory_ops) {
            val target = op.target.trim().uppercase()
            val action = op.op.trim().lowercase()
            if (target !in setOf("MEMORY", "USER") || action !in setOf("add", "replace", "remove")) {
                rejectedCount++
                continue
            }
            val cleanText = op.text.trim()
            if (action != "remove") {
                if (cleanText.isBlank() || cleanText.length > MAX_MEMORY_CHARS) {
                    rejectedCount++
                    continue
                }
                if (containsSecret(cleanText) || ThreatScanner.scanText(cleanText, ThreatScanner.Scope.STRICT) != null) {
                    rejectedCount++
                    continue
                }
            }
            val pool = if (target == "USER") existingUser else existingMem
            val dupMatch = pool.firstOrNull { jaccardSimilarity(it, cleanText) >= JACCARD_DUPLICATE_THRESHOLD }
            val effectiveAction = when {
                action == "add" && dupMatch != null -> {
                    if (dupMatch.equals(cleanText, ignoreCase = true)) {
                        rejectedCount++
                        continue
                    }
                    "replace"
                }
                else -> action
            }
            val oldText = op.oldText.ifBlank { dupMatch.orEmpty() }
            val isLowRisk = effectiveAction != "remove" && cleanText.length <= MAX_MEMORY_CHARS && !usedTemplateFallback
            val shouldAutoApply = mode == MODE_AUTO_LOW_RISK && isLowRisk && autoAppliedToday < DAILY_AUTO_CAP

            val payload = LearningEventPayload(
                title = "$target ${effectiveAction}: ${cleanText.ifBlank { oldText }.take(48)}",
                summary = cleanText.ifBlank { oldText },
                reason = op.reason.ifBlank { "Captured from run reflection" },
                source = if (usedTemplateFallback) "template" else "reflection",
                target = target,
                op = effectiveAction,
                oldText = oldText,
                newText = cleanText,
                needsReview = usedTemplateFallback || !isLowRisk
            )

            val event = LearningEventEntity(
                id = "le_${UUID.randomUUID().toString().take(12)}",
                runId = digest.runId,
                kind = "MEMORY",
                status = "PENDING",
                payloadJson = json.encodeToString(payload),
                risk = if (isLowRisk) "LOW" else "HIGH",
                createdAt = System.currentTimeMillis()
            )
            database.v6Dao().upsertLearningEvent(event)
            if (shouldAutoApply) {
                if (applyEventInternal(event, payload)) {
                    autoAppliedToday++
                    autoAppliedNow++
                    createdEvents.add(event.copy(status = "APPLIED", appliedAt = System.currentTimeMillis()))
                } else {
                    pendingNow++
                    createdEvents.add(event)
                }
            } else {
                pendingNow++
                createdEvents.add(event)
            }
        }

        // 2. Validate & process skill_ops
        for (sop in parsed.skill_ops) {
            val action = sop.op.trim().lowercase()
            if (action == "none") continue
            val cleanName = sop.name.trim().lowercase()
            if (cleanName.isBlank() || action !in setOf("create", "patch")) {
                rejectedCount++
                continue
            }
            val desc = sop.description.trim().take(MAX_SKILL_DESC_CHARS)
            if (action == "create") {
                if (sop.steps.size < 3 || sop.verification.isBlank()) {
                    rejectedCount++
                    continue
                }
                val combined = buildString {
                    appendLine(cleanName)
                    appendLine(desc)
                    sop.steps.forEach { appendLine(it) }
                    sop.pitfalls.forEach { appendLine(it) }
                    appendLine(sop.verification)
                }
                if (containsSecret(combined) || ThreatScanner.scanText(combined, ThreatScanner.Scope.STRICT) != null) {
                    rejectedCount++
                    continue
                }
                // Reject over-specific skills containing absolute paths from this run's workspace
                if (hasOverSpecificAbsolutePath(sop.steps, digest.workspaceRootPath)) {
                    rejectedCount++
                    continue
                }
                val markdown = buildSkillMarkdown(sop)
                val payload = LearningEventPayload(
                    title = "New skill: $cleanName",
                    summary = desc,
                    reason = sop.reason.ifBlank { "Reusable workflow discovered" },
                    source = if (usedTemplateFallback) "template" else "reflection",
                    target = "SKILL",
                    op = "create",
                    oldText = "",
                    newText = markdown,
                    skillName = cleanName,
                    skillDescription = desc,
                    needsReview = true
                )
                val event = LearningEventEntity(
                    id = "le_${UUID.randomUUID().toString().take(12)}",
                    runId = digest.runId,
                    kind = "SKILL",
                    status = "PENDING",
                    payloadJson = json.encodeToString(payload),
                    risk = "HIGH",
                    createdAt = System.currentTimeMillis()
                )
                database.v6Dao().upsertLearningEvent(event)
                pendingNow++
                createdEvents.add(event)
            } else {
                // patch
                val patch = sop.patch
                if (patch == null || patch.find.isBlank() || patch.replace.isBlank()) {
                    rejectedCount++
                    continue
                }
                if (containsSecret(patch.replace) || ThreatScanner.scanText(patch.replace, ThreatScanner.Scope.STRICT) != null) {
                    rejectedCount++
                    continue
                }
                val existing = database.hermesDao().getSkillByName(cleanName)
                val payload = LearningEventPayload(
                    title = "Patch skill: $cleanName",
                    summary = "${patch.find.take(40)} → ${patch.replace.take(40)}",
                    reason = sop.reason.ifBlank { "Refined skill step after run feedback" },
                    source = if (usedTemplateFallback) "template" else "reflection",
                    target = "SKILL",
                    op = "patch",
                    oldText = patch.find,
                    newText = patch.replace,
                    skillName = cleanName,
                    skillDescription = existing?.description ?: desc,
                    needsReview = usedTemplateFallback
                )
                val isLowRisk = !usedTemplateFallback && existing != null
                val shouldAutoApply = mode == MODE_AUTO_LOW_RISK && isLowRisk && autoAppliedToday < DAILY_AUTO_CAP
                val event = LearningEventEntity(
                    id = "le_${UUID.randomUUID().toString().take(12)}",
                    runId = digest.runId,
                    kind = "SKILL",
                    status = "PENDING",
                    payloadJson = json.encodeToString(payload),
                    risk = if (isLowRisk) "LOW" else "HIGH",
                    createdAt = System.currentTimeMillis()
                )
                database.v6Dao().upsertLearningEvent(event)
                if (shouldAutoApply) {
                    if (applyEventInternal(event, payload)) {
                        autoAppliedToday++
                        autoAppliedNow++
                        createdEvents.add(event.copy(status = "APPLIED", appliedAt = System.currentTimeMillis()))
                    } else {
                        pendingNow++
                        createdEvents.add(event)
                    }
                } else {
                    pendingNow++
                    createdEvents.add(event)
                }
            }
        }

        return ReflectionResult(
            triggered = true,
            eventsCreated = createdEvents,
            autoAppliedCount = autoAppliedNow,
            pendingReviewCount = pendingNow,
            rejectedByValidationCount = rejectedCount,
            usedTemplateFallback = usedTemplateFallback
        )
    }

    suspend fun acceptEvent(eventId: String, editedNewText: String? = null): Boolean {
        val event = database.v6Dao().getLearningEvent(eventId) ?: return false
        val basePayload = runCatching { json.decodeFromString<LearningEventPayload>(event.payloadJson) }.getOrNull() ?: return false
        val payload = if (editedNewText != null) basePayload.copy(newText = editedNewText.trim()) else basePayload
        if (payload.newText.isNotBlank() && (containsSecret(payload.newText) || ThreatScanner.scanText(payload.newText, ThreatScanner.Scope.STRICT) != null)) {
            return false
        }
        val updated = event.copy(payloadJson = json.encodeToString(payload))
        database.v6Dao().upsertLearningEvent(updated)
        return applyEventInternal(updated, payload)
    }

    suspend fun rejectEvent(eventId: String): Boolean {
        val event = database.v6Dao().getLearningEvent(eventId) ?: return false
        database.v6Dao().updateLearningEventStatus(event.id, "REJECTED", null)
        return true
    }

    suspend fun rollbackEvent(eventId: String): Boolean {
        val event = database.v6Dao().getLearningEvent(eventId) ?: return false
        val payload = runCatching { json.decodeFromString<LearningEventPayload>(event.payloadJson) }.getOrNull() ?: return false
        val ok = when (payload.target.uppercase()) {
            "MEMORY", "USER" -> {
                val tgt = payload.target.lowercase()
                when (payload.op.lowercase()) {
                    "add" -> hermesMemoryEngine.applyMutation(tgt, "remove", payload.newText, payload.newText, "learning_rollback").isSuccess
                    "replace" -> hermesMemoryEngine.applyMutation(tgt, "replace", payload.oldText, payload.newText, "learning_rollback").isSuccess
                    "remove" -> hermesMemoryEngine.applyMutation(tgt, "add", payload.oldText, "", "learning_rollback").isSuccess
                    else -> false
                }
            }
            "SKILL" -> {
                val skill = database.hermesDao().getSkillByName(payload.skillName)
                when {
                    skill != null && payload.op == "patch" -> skillManager.rollbackSkill(skill.id).isSuccess
                    skill != null && payload.op == "create" -> {
                        skillManager.toggleSkill(skill.id, false)
                        true
                    }
                    else -> false
                }
            }
            else -> false
        }
        if (ok) {
            database.v6Dao().updateLearningEventStatus(event.id, "ROLLED_BACK", null)
        }
        return ok
    }

    private suspend fun applyEventInternal(event: LearningEventEntity, payload: LearningEventPayload): Boolean {
        val ok = when (payload.target.uppercase()) {
            "MEMORY", "USER" -> {
                hermesMemoryEngine.applyMutation(
                    target = payload.target.lowercase(),
                    action = payload.op.lowercase(),
                    content = payload.newText,
                    oldText = payload.oldText,
                    actorEmployeeId = "reflection_service"
                ).isSuccess
            }
            "SKILL" -> {
                when (payload.op.lowercase()) {
                    "create" -> skillManager.createOrUpdateSkill(
                        name = payload.skillName,
                        description = payload.skillDescription.ifBlank { payload.summary },
                        markdownBody = payload.newText,
                        originTaskId = event.runId
                    ).isSuccess
                    "patch" -> skillManager.patchSkill(
                        name = payload.skillName,
                        find = payload.oldText,
                        replace = payload.newText,
                        reason = payload.reason,
                        createdBy = "AGENT"
                    ).isSuccess
                    else -> false
                }
            }
            else -> false
        }
        if (ok) {
            database.v6Dao().updateLearningEventStatus(event.id, "APPLIED", System.currentTimeMillis())
        }
        return ok
    }

    private fun buildDigestPrompt(d: ReflectionRunDigest): String = buildString {
        appendLine(REFLECTION_PROMPT_TEMPLATE)
        appendLine()
        appendLine("=== RUN DIGEST (id=${d.runId}) ===")
        appendLine("Goal: ${d.goal.take(400)}")
        appendLine("Gate passed: ${d.gatePassed} (${d.gateVerdictDetail.take(180)})")
        if (d.chairmanCorrections.isNotEmpty()) {
            appendLine("Chairman corrections (verbatim):")
            d.chairmanCorrections.forEach { appendLine("- ${it.take(240)}") }
        }
        if (d.toolSummaryLines.isNotEmpty()) {
            appendLine("Tools called (${d.toolCallsCount}):")
            d.toolSummaryLines.take(30).forEach { appendLine("- ${it.take(160)}") }
        }
        if (d.errorFixes.isNotEmpty()) {
            appendLine("Errors & fixes:")
            d.errorFixes.take(10).forEach { appendLine("- ${it.take(200)}") }
        }
        if (d.skillsUsed.isNotEmpty()) {
            appendLine("Skills used: ${d.skillsUsed.joinToString { "${it.first}(ok=${it.second})" }}")
        }
        if (d.finalSummary.isNotBlank()) appendLine("Final summary: ${d.finalSummary.take(400)}")
        if (d.currentMemoryEntries.isNotEmpty()) {
            appendLine("Current MEMORY: ${d.currentMemoryEntries.take(12).joinToString(" | ").take(800)}")
        }
        if (d.currentUserEntries.isNotEmpty()) {
            appendLine("Current USER: ${d.currentUserEntries.take(10).joinToString(" | ").take(600)}")
        }
    }.trim()

    private fun extractReflectionJson(raw: String?): ReflectionOutput? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        val candidate = cleaned.substring(start, end + 1)
        return runCatching { json.decodeFromString<ReflectionOutput>(candidate) }.getOrNull()
    }

    private fun hasOverSpecificAbsolutePath(steps: List<String>, workspaceRootPath: String): Boolean {
        val absRegex = Regex("(?:/data/user/|/storage/emulated/|/app/applet/|C:\\\\Users\\\\)")
        return steps.any { step ->
            (workspaceRootPath.isNotBlank() && step.contains(workspaceRootPath)) ||
                absRegex.containsMatchIn(step)
        }
    }

    private fun buildSkillMarkdown(sop: ReflectionSkillOp): String = buildString {
        appendLine("# ${sop.name}")
        appendLine()
        appendLine(sop.description.trim())
        appendLine()
        appendLine("## Steps")
        sop.steps.forEachIndexed { i, s -> appendLine("${i + 1}. ${s.trim()}") }
        if (sop.pitfalls.isNotEmpty()) {
            appendLine()
            appendLine("## Pitfalls")
            sop.pitfalls.forEach { appendLine("- ${it.trim()}") }
        }
        appendLine()
        appendLine("## Verification")
        append(sop.verification.trim())
    }.trim()

    private fun buildTemplateFallback(d: ReflectionRunDigest): ReflectionOutput {
        val lessons = mutableListOf<ReflectionMemoryOp>()
        if (d.gatePassed && d.finalSummary.isNotBlank()) {
            lessons.add(
                ReflectionMemoryOp(
                    op = "add",
                    target = "MEMORY",
                    text = "Run lesson: ${d.goal.take(60)} -> ${d.finalSummary.lineSequence().firstOrNull().orEmpty().take(120)}",
                    reason = "Template fallback (reflection model unavailable)"
                )
            )
        }
        return ReflectionOutput(run_quality = if (d.gatePassed) 4 else 2, memory_ops = lessons)
    }
}
