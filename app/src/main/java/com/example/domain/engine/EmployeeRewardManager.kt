package com.example.domain.engine

import com.example.data.room.AppDatabase
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.SettingEntity
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

@Serializable
data class EarnedBadge(
    val id: String,
    val title: String,
    val titleAr: String,
    val description: String,
    val iconEmoji: String,
    val xpBonus: Int,
    val awardedAt: Long
)

@Serializable
data class EmployeeRewardProfile(
    val employeeId: String,
    val totalXp: Int = 0,
    val level: Int = 1,
    val rankTitle: String = "Junior Specialist",
    val badges: List<EarnedBadge> = emptyList(),
    val totalTasksCompleted: Int = 0,
    val totalTokensSaved: Long = 0L
)

class EmployeeRewardManager(
    private val database: AppDatabase,
    private val operationRecorder: OperationEventRecorder? = null
) {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    companion object {
        const val KEY_PREFIX = "employee_reward_profile_"

        val AVAILABLE_BADGES = mapOf(
            "speed_master" to EarnedBadge(
                id = "speed_master",
                title = "Speed Master",
                titleAr = "سهم السرعة",
                description = "Completed task deliverable directly in 3 steps or fewer.",
                iconEmoji = "⚡",
                xpBonus = 150,
                awardedAt = 0L
            ),
            "problem_solver" to EarnedBadge(
                id = "problem_solver",
                title = "Problem Solver",
                titleAr = "حلّال المشاكل",
                description = "Overcame a tool failure and diagnosed/solved the problem independently.",
                iconEmoji = "🏆",
                xpBonus = 250,
                awardedAt = 0L
            ),
            "doc_artisan" to EarnedBadge(
                id = "doc_artisan",
                title = "Document Artisan",
                titleAr = "مهندس المستندات",
                description = "Generated a high-quality PDF or multi-page executive document.",
                iconEmoji = "📄",
                xpBonus = 200,
                awardedAt = 0L
            ),
            "terminal_master" to EarnedBadge(
                id = "terminal_master",
                title = "Terminal Master",
                titleAr = "خبير الطرفية والأوامر",
                description = "Executed shell commands and internal terminal tools successfully.",
                iconEmoji = "💻",
                xpBonus = 180,
                awardedAt = 0L
            ),
            "code_innovator" to EarnedBadge(
                id = "code_innovator",
                title = "Code Innovator",
                titleAr = "مبتكر الأكواد",
                description = "Created or patched production code and executable scripts.",
                iconEmoji = "💡",
                xpBonus = 220,
                awardedAt = 0L
            ),
            "flawless_execution" to EarnedBadge(
                id = "flawless_execution",
                title = "Flawless Execution",
                titleAr = "دقة استثنائية",
                description = "Passed all QA and acceptance criteria with flying colors.",
                iconEmoji = "🎯",
                xpBonus = 300,
                awardedAt = 0L
            )
        )
    }

    suspend fun getProfile(employeeId: String): EmployeeRewardProfile {
        val raw = database.storageDao().getSetting("$KEY_PREFIX$employeeId")
        return raw?.let {
            runCatching { json.decodeFromString<EmployeeRewardProfile>(it) }.getOrNull()
        } ?: EmployeeRewardProfile(employeeId = employeeId)
    }

    suspend fun getBadgeTitlesForPrompt(employeeId: String): List<String> {
        val profile = getProfile(employeeId)
        if (profile.badges.isEmpty()) return emptyList()
        return profile.badges.takeLast(4).map { "${it.iconEmoji} ${it.titleAr} (+${it.xpBonus} XP)" }
    }

    suspend fun evaluateAndAward(
        employee: EmployeeEntity,
        projectId: String,
        taskId: String,
        stepsTaken: Int,
        traceEntries: List<ToolCallTraceEntry>,
        hasHadFailures: Boolean,
        generatedDoc: Boolean
    ): List<EarnedBadge> {
        val currentProfile = getProfile(employee.id)
        val existingBadgeIds = currentProfile.badges.map { it.id }.toSet()
        val newBadges = mutableListOf<EarnedBadge>()
        val now = System.currentTimeMillis()

        // 1. Speed Master
        if (stepsTaken in 1..3 && "speed_master" !in existingBadgeIds) {
            AVAILABLE_BADGES["speed_master"]?.let {
                newBadges.add(it.copy(awardedAt = now))
            }
        }

        // 2. Problem Solver (had a failure in trace but completed task successfully)
        val hasFailedCallInTrace = traceEntries.any { !it.success }
        if ((hasHadFailures || hasFailedCallInTrace) && "problem_solver" !in existingBadgeIds) {
            AVAILABLE_BADGES["problem_solver"]?.let {
                newBadges.add(it.copy(awardedAt = now))
            }
        }

        // 3. Document Artisan
        val hasDocTool = generatedDoc || traceEntries.any { it.tool == "file.write" && it.argumentsJson.contains(".pdf", ignoreCase = true) }
        if (hasDocTool && "doc_artisan" !in existingBadgeIds) {
            AVAILABLE_BADGES["doc_artisan"]?.let {
                newBadges.add(it.copy(awardedAt = now))
            }
        }

        // 4. Terminal Master
        val usedTerminal = traceEntries.any { it.tool.startsWith("termux.") || it.tool.startsWith("terminal.") }
        if (usedTerminal && "terminal_master" !in existingBadgeIds) {
            AVAILABLE_BADGES["terminal_master"]?.let {
                newBadges.add(it.copy(awardedAt = now))
            }
        }

        // 5. Code Innovator
        val usedCode = traceEntries.any { it.tool.startsWith("file.patch") || it.argumentsJson.contains(".kt") || it.argumentsJson.contains(".py") || it.argumentsJson.contains(".sh") }
        if (usedCode && "code_innovator" !in existingBadgeIds) {
            AVAILABLE_BADGES["code_innovator"]?.let {
                newBadges.add(it.copy(awardedAt = now))
            }
        }

        val totalEarnedXp = newBadges.sumOf { it.xpBonus } + 50 // Base task XP
        val updatedTotalXp = currentProfile.totalXp + totalEarnedXp
        val updatedLevel = (updatedTotalXp / 500) + 1
        val updatedRank = when (updatedLevel) {
            1 -> "Junior Specialist"
            2 -> "Senior Specialist"
            3 -> "Lead Architect"
            4 -> "Principal Fellow"
            else -> "Company Legend"
        }

        val updatedBadges = currentProfile.badges + newBadges
        val updatedProfile = currentProfile.copy(
            totalXp = updatedTotalXp,
            level = updatedLevel,
            rankTitle = updatedRank,
            badges = updatedBadges,
            totalTasksCompleted = currentProfile.totalTasksCompleted + 1
        )

        database.storageDao().putSetting(
            SettingEntity(
                key = "$KEY_PREFIX${employee.id}",
                value = json.encodeToString(updatedProfile)
            )
        )

        if (newBadges.isNotEmpty()) {
            val badgeSummary = newBadges.joinToString(", ") { "${it.iconEmoji} ${it.titleAr}" }
            operationRecorder?.recordInstant(
                category = "REWARD",
                projectId = projectId,
                taskId = taskId,
                employeeId = employee.id,
                title = "🎉 مكافأة جديدة للموظف ${employee.name}!",
                detail = "حصل على: $badgeSummary (+${totalEarnedXp} XP) — رتبة: $updatedRank",
                status = "SUCCESS",
                mirrorToAudit = true
            )
        }

        return newBadges
    }
}
