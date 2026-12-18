package com.example.domain.usecases

import androidx.room.withTransaction
import com.example.data.room.AppDatabase
import com.example.data.room.entity.AuditLogEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.MeetingEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskEntity
import com.example.data.room.entity.VoteEntity
import com.example.domain.models.ChatMessage
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.LlmRequest
import com.example.domain.models.MeetingType
import com.example.domain.models.MessageRole
import com.example.domain.models.MessageScope
import com.example.domain.models.ModelRoute
import com.example.domain.models.Part
import com.example.domain.models.PlannedTaskDto
import com.example.domain.models.ProjectPlanDto
import com.example.domain.models.ResolvedEmployeeRoutes
import com.example.domain.models.RiskLevel
import com.example.domain.models.StreamEvent
import com.example.domain.models.TaskStatus
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProjectRepository
import com.example.domain.repository.ProviderRepository
import kotlinx.coroutines.flow.first
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

@Serializable
data class MeetingTurnDto(
    val position: String = "",
    val evidence: List<String> = emptyList(),
    val challengesLeadingIdea: Boolean = false,
    val challengeTarget: String = "",
    val proposalOrAction: String = ""
)

@Serializable
data class MeetingVoteDto(
    val option: String = "PROCEED",
    val rationale: String = ""
)

@Serializable
data class MeetingActionItemDto(
    val title: String = "",
    val description: String = "",
    val departmentId: String = "",
    val ownerId: String = "",
    val reviewerId: String = "",
    val riskLevel: RiskLevel = RiskLevel.MEDIUM,
    val acceptanceCriteria: String = ""
)

@Serializable
data class MeetingMinutesDto(
    val summary: String = "",
    val decisions: List<String> = emptyList(),
    val openRisks: List<String> = emptyList(),
    val actionItems: List<MeetingActionItemDto> = emptyList(),
    val totalRounds: Int = 1,
    val consensusOption: String? = null
)

/**
 * Multi-agent Meeting, Compaction, Voting, Minutes, Interjection & Channel Engine (Section 9).
 */
class MeetingEngine(
    private val database: AppDatabase,
    private val organizationRepository: OrganizationRepository,
    private val providerRepository: ProviderRepository,
    private val projectRepository: ProjectRepository,
    private val modelResolver: EmployeeModelResolver,
    private val fallbackExecutor: FallbackLlmExecutor
) {
    companion object {
        const val KEY_MAX_MEETING_ROUNDS = "limit_max_meeting_rounds"
        const val DEFAULT_MAX_MEETING_ROUNDS = 4
    }

    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    suspend fun createAndRunMeeting(
        projectId: String,
        type: MeetingType,
        agenda: String,
        participantIds: List<String>,
        facilitatorId: String = "emp_coo"
    ): Result<String> = runCatching {
        val project = database.projectDao().getProject(projectId)
            ?: throw IllegalArgumentException("Project '$projectId' not found")
        val cleanAgenda = agenda.trim()
        require(cleanAgenda.isNotEmpty()) { "Meeting agenda cannot be empty." }

        val activeEmployees = organizationRepository.observeEmployees().first()
            .filter { it.status == EmployeeStatus.ACTIVE }
        require(activeEmployees.size >= 3) { "At least 3 ACTIVE employees are required to hold a meeting." }

        val chosenParticipants = participantIds
            .mapNotNull { id -> activeEmployees.firstOrNull { it.id == id } }
            .distinctBy { it.id }
            .toMutableList()
        for (candidate in activeEmployees) {
            if (chosenParticipants.size >= 3) break
            if (chosenParticipants.none { it.id == candidate.id }) {
                chosenParticipants.add(candidate)
            }
        }
        val finalParticipants = chosenParticipants.take(6)
        val facilitator = activeEmployees.firstOrNull { it.id == facilitatorId } ?: finalParticipants.first()

        val maxRounds = database.storageDao().getSetting(KEY_MAX_MEETING_ROUNDS)
            ?.toIntOrNull()?.coerceIn(1, 10) ?: DEFAULT_MAX_MEETING_ROUNDS

        val meetingId = "mtg_${UUID.randomUUID().toString().take(8)}"
        val now = System.currentTimeMillis()
        var meeting = MeetingEntity(
            id = meetingId,
            projectId = projectId,
            type = type,
            agenda = cleanAgenda,
            participantsJson = json.encodeToString(finalParticipants.map { it.id }),
            status = "IN_PROGRESS",
            summaryCompaction = null,
            minutesJson = null,
            createdAt = now
        )
        database.collaborationDao().upsertMeeting(meeting)

        // Facilitator opens meeting with agenda
        database.collaborationDao().insertMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                scope = MessageScope.MEETING,
                scopeId = meetingId,
                authorId = facilitator.id,
                content = "[${type.name} Opened by ${facilitator.name}] Agenda: $cleanAgenda. Participants: ${finalParticipants.joinToString(", ") { it.name }}.",
                createdAt = now
            )
        )
        database.collaborationDao().insertMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                scope = MessageScope.OPS,
                scopeId = projectId,
                authorId = facilitator.id,
                content = "Started ${type.name} meeting '$cleanAgenda' with ${finalParticipants.size} participants.",
                createdAt = now
            )
        )

        val handbook = organizationRepository.getCompanyHandbook()
        var roundsExecuted = 0
        var consensusOption: String? = null

        for (round in 1..maxRounds) {
            roundsExecuted = round
            var challengedThisRound = false

            finalParticipants.forEachIndexed { idx, participant ->
                // Re-read live transcript before every turn so Chairman interjections take immediate effect!
                val liveMessages = database.collaborationDao().getMessages(MessageScope.MEETING, meetingId)
                val mustChallenge = !challengedThisRound && (idx == finalParticipants.lastIndex || participant.id == "emp_cqo" || participant.id == "emp_scope_guard")
                val turnDto = runSpeakerTurn(
                    project = project,
                    meeting = meeting,
                    round = round,
                    speaker = participant,
                    handbook = handbook,
                    compactedSummary = meeting.summaryCompaction,
                    recentMessages = liveMessages.takeLast(12),
                    mustChallengeLeadingIdea = mustChallenge
                )

                if (turnDto.challengesLeadingIdea) {
                    challengedThisRound = true
                }

                val formattedContent = buildString {
                    appendLine("[Round $round] ${turnDto.position}")
                    if (turnDto.evidence.isNotEmpty()) {
                        appendLine("Evidence: ${turnDto.evidence.joinToString("; ")}")
                    }
                    if (turnDto.challengesLeadingIdea) {
                        appendLine("Challenge (${turnDto.challengeTarget.ifBlank { "leading proposal" }}): YES")
                    }
                    if (turnDto.proposalOrAction.isNotBlank()) {
                        append("Proposal: ${turnDto.proposalOrAction}")
                    }
                }.trim()

                database.collaborationDao().insertMessage(
                    MessageEntity(
                        id = UUID.randomUUID().toString(),
                        scope = MessageScope.MEETING,
                        scopeId = meetingId,
                        authorId = participant.id,
                        content = formattedContent,
                        createdAt = System.currentTimeMillis()
                    )
                )
            }

            // Structured vote round
            val roundMessages = database.collaborationDao().getMessages(MessageScope.MEETING, meetingId)
            val roundVotes = mutableListOf<VoteEntity>()
            for (participant in finalParticipants) {
                val voteDto = castParticipantVote(
                    project = project,
                    meeting = meeting,
                    round = round,
                    voter = participant,
                    compactedSummary = meeting.summaryCompaction,
                    recentMessages = roundMessages.takeLast(12)
                )
                val voteEntity = VoteEntity(
                    id = "vote_${UUID.randomUUID().toString().take(8)}",
                    meetingId = meetingId,
                    round = round,
                    employeeId = participant.id,
                    option = voteDto.option.trim().ifEmpty { "APPROVE_WITH_CHECKS" }.uppercase(),
                    rationale = voteDto.rationale.trim()
                )
                database.collaborationDao().insertVote(voteEntity)
                roundVotes.add(voteEntity)
            }

            // Compact round via Utility Model
            val postVoteMsgs = database.collaborationDao().getMessages(MessageScope.MEETING, meetingId)
            val compacted = compactRoundWithUtilityModel(
                project = project,
                meeting = meeting,
                round = round,
                messages = postVoteMsgs,
                votes = roundVotes,
                fallbackEmployee = facilitator
            )
            meeting = meeting.copy(summaryCompaction = compacted)
            database.collaborationDao().upsertMeeting(meeting)

            // Check consensus (>= 75% on same option, provided a challenge occurred)
            val topOption = roundVotes.groupingBy { it.option }.eachCount().maxByOrNull { it.value }
            if (topOption != null && topOption.value * 4 >= finalParticipants.size * 3 && challengedThisRound) {
                consensusOption = topOption.key
                break
            }
        }

        // Generate structured minutes
        val allMsgs = database.collaborationDao().getMessages(MessageScope.MEETING, meetingId)
        val allVotes = database.collaborationDao().getVotesForMeeting(meetingId)
        val minutes = generateMinutes(
            project = project,
            meeting = meeting,
            facilitator = facilitator,
            activeEmployees = activeEmployees,
            roundsExecuted = roundsExecuted,
            consensusOption = consensusOption,
            messages = allMsgs,
            votes = allVotes
        )

        meeting = meeting.copy(
            status = "COMPLETED",
            minutesJson = json.encodeToString(minutes)
        )
        database.withTransaction {
            database.collaborationDao().upsertMeeting(meeting)
            database.collaborationDao().insertMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    scope = MessageScope.OPS,
                    scopeId = projectId,
                    authorId = facilitator.id,
                    content = "Completed ${type.name} meeting '$cleanAgenda' in $roundsExecuted round(s). Decisions: ${minutes.decisions.size}, Action items: ${minutes.actionItems.size}.",
                    createdAt = System.currentTimeMillis()
                )
            )
            database.storageDao().insertAuditLog(
                AuditLogEntity(
                    id = UUID.randomUUID().toString(),
                    actor = facilitator.id,
                    action = "MEETING_COMPLETED",
                    detail = "Meeting $meetingId (${type.name}) finished in $roundsExecuted rounds with ${minutes.actionItems.size} action item(s).",
                    createdAt = System.currentTimeMillis()
                )
            )
        }
        meetingId
    }

    suspend fun interjectInMeeting(
        meetingId: String,
        text: String,
        triggerAdaptiveResponse: Boolean = true
    ): Result<Unit> = runCatching {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "Interjection text cannot be empty." }
        val meeting = database.collaborationDao().getMeeting(meetingId)
            ?: throw IllegalArgumentException("Meeting '$meetingId' not found")
        val now = System.currentTimeMillis()

        database.collaborationDao().insertMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                scope = MessageScope.MEETING,
                scopeId = meetingId,
                authorId = "chairman",
                content = "[CHAIRMAN INTERJECTION]: $clean",
                createdAt = now
            )
        )
        database.storageDao().insertAuditLog(
            AuditLogEntity(
                id = UUID.randomUUID().toString(),
                actor = "chairman",
                action = "CHAIRMAN_MEETING_INTERJECTION",
                detail = "Chairman interjected in meeting $meetingId: ${clean.take(160)}",
                createdAt = now
            )
        )

        if (triggerAdaptiveResponse && meeting.status == "COMPLETED") {
            val project = database.projectDao().getProject(meeting.projectId) ?: return@runCatching
            val participantIds = runCatching { json.decodeFromString<List<String>>(meeting.participantsJson) }
                .getOrDefault(emptyList())
            val activeEmployees = organizationRepository.observeEmployees().first()
                .filter { it.status == EmployeeStatus.ACTIVE }
            val lead = participantIds.firstNotNullOfOrNull { id -> activeEmployees.firstOrNull { it.id == id } }
                ?: activeEmployees.firstOrNull { it.id == "emp_coo" }
                ?: return@runCatching

            val msgs = database.collaborationDao().getMessages(MessageScope.MEETING, meetingId)
            val turn = runSpeakerTurn(
                project = project,
                meeting = meeting,
                round = 99,
                speaker = lead,
                handbook = organizationRepository.getCompanyHandbook(),
                compactedSummary = meeting.summaryCompaction,
                recentMessages = msgs.takeLast(12),
                mustChallengeLeadingIdea = false
            )
            database.collaborationDao().insertMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    scope = MessageScope.MEETING,
                    scopeId = meetingId,
                    authorId = lead.id,
                    content = "[Adapted to Chairman] ${turn.position}\nAction: ${turn.proposalOrAction}".trim(),
                    createdAt = System.currentTimeMillis()
                )
            )
            val refreshedMsgs = database.collaborationDao().getMessages(MessageScope.MEETING, meetingId)
            val votes = database.collaborationDao().getVotesForMeeting(meetingId)
            val updatedCompaction = compactRoundWithUtilityModel(project, meeting, 99, refreshedMsgs, votes, lead)
            val updatedMinutes = generateMinutes(
                project = project,
                meeting = meeting,
                facilitator = lead,
                activeEmployees = activeEmployees,
                roundsExecuted = (votes.maxOfOrNull { it.round } ?: 1),
                consensusOption = null,
                messages = refreshedMsgs,
                votes = votes
            )
            database.collaborationDao().upsertMeeting(
                meeting.copy(
                    summaryCompaction = updatedCompaction,
                    minutesJson = json.encodeToString(updatedMinutes)
                )
            )
        }
    }

    suspend fun convertActionItemsToTasks(meetingId: String): Result<String> = runCatching {
        val meeting = database.collaborationDao().getMeeting(meetingId)
            ?: throw IllegalArgumentException("Meeting '$meetingId' not found")
        val project = database.projectDao().getProject(meeting.projectId)
            ?: throw IllegalArgumentException("Project '${meeting.projectId}' not found")
        val minutes = meeting.minutesJson?.let {
            runCatching { json.decodeFromString<MeetingMinutesDto>(it) }.getOrNull()
        } ?: throw IllegalStateException("Meeting has no minutes to convert.")
        require(minutes.actionItems.isNotEmpty()) { "No action items recorded in meeting minutes." }

        val activeEmployees = organizationRepository.observeEmployees().first()
            .filter { it.status == EmployeeStatus.ACTIVE }
        val defaultOwner = activeEmployees.firstOrNull { it.id == "emp_swe" } ?: activeEmployees.first()
        val defaultReviewer = activeEmployees.firstOrNull { it.id == "emp_cqo" && it.id != defaultOwner.id }
            ?: activeEmployees.firstOrNull { it.id != defaultOwner.id }
            ?: defaultOwner

        val existingIds = database.projectDao().getTasksForProject(project.id).map { it.id }.toMutableSet()
        val plannedTasks = minutes.actionItems.mapIndexed { idx, item ->
            var candidateId = "t_mtg_${meetingId.takeLast(4)}_${idx + 1}"
            while (candidateId in existingIds) {
                candidateId = "${candidateId}_x"
            }
            existingIds.add(candidateId)

            val owner = activeEmployees.firstOrNull { it.id == item.ownerId } ?: defaultOwner
            val reviewer = activeEmployees.firstOrNull { it.id == item.reviewerId && it.id != owner.id }
                ?: activeEmployees.firstOrNull { it.id != owner.id }
                ?: defaultReviewer

            PlannedTaskDto(
                id = candidateId,
                title = item.title.ifBlank { "Meeting Action ${idx + 1}" },
                description = item.description.ifBlank { meeting.agenda },
                departmentId = item.departmentId.ifBlank { owner.departmentId },
                ownerId = owner.id,
                reviewerId = reviewer.id,
                riskLevel = item.riskLevel,
                acceptanceCriteria = item.acceptanceCriteria.ifBlank { "Verified completion of action item from meeting $meetingId" },
                dependsOnIds = emptyList(),
                estimatedCostUsd = 0.05
            )
        }

        if (project.planLocked) {
            val crId = projectRepository.submitChangeRequest(
                projectId = project.id,
                description = "Add ${plannedTasks.size} action item task(s) from ${meeting.type.name} meeting: ${meeting.agenda.take(100)}",
                impactSummary = plannedTasks.joinToString("; ") { "${it.title} -> ${it.ownerId}" },
                addedTasks = plannedTasks
            ).getOrThrow()
            "Submitted Change Request ($crId) for ${plannedTasks.size} action item(s)."
        } else {
            val now = System.currentTimeMillis()
            val entities = plannedTasks.mapIndexed { idx, dto ->
                TaskEntity(
                    id = dto.id,
                    projectId = project.id,
                    title = dto.title,
                    description = dto.description,
                    ownerId = dto.ownerId,
                    reviewerId = dto.reviewerId,
                    riskLevel = dto.riskLevel,
                    acceptanceCriteria = dto.acceptanceCriteria,
                    status = TaskStatus.Backlog,
                    createdAt = now + idx,
                    updatedAt = now + idx
                )
            }
            database.withTransaction {
                database.projectDao().upsertTasks(entities)
                val currentPlan = project.planJson?.let {
                    runCatching { json.decodeFromString<ProjectPlanDto>(it) }.getOrNull()
                }
                if (currentPlan != null) {
                    val merged = currentPlan.tasks + plannedTasks
                    val updatedPlan = currentPlan.copy(
                        tasks = merged,
                        totalEstimatedCostUsd = merged.sumOf { it.estimatedCostUsd }
                    )
                    database.projectDao().upsertProject(project.copy(planJson = json.encodeToString(updatedPlan)))
                }
                database.storageDao().insertAuditLog(
                    AuditLogEntity(
                        id = UUID.randomUUID().toString(),
                        actor = "meeting_engine",
                        action = "MEETING_TASKS_ADDED",
                        detail = "Added ${entities.size} task(s) from meeting $meetingId to unlocked plan.",
                        createdAt = now
                    )
                )
            }
            "Added ${entities.size} task(s) directly to unlocked plan."
        }
    }

    suspend fun sendChannelMessage(
        departmentId: String,
        text: String,
        language: String
    ): Result<Unit> = runCatching {
        val clean = text.trim()
        require(clean.isNotEmpty()) { "Channel message cannot be empty." }
        val dept = database.organizationDao().getDepartment(departmentId)
            ?: throw IllegalArgumentException("Department '$departmentId' not found")
        val now = System.currentTimeMillis()

        database.collaborationDao().insertMessage(
            MessageEntity(
                id = UUID.randomUUID().toString(),
                scope = MessageScope.CHANNEL,
                scopeId = departmentId,
                authorId = "chairman",
                content = clean,
                createdAt = now
            )
        )

        val deptStaff = organizationRepository.observeEmployees().first()
            .filter { it.status == EmployeeStatus.ACTIVE }
        val responder = deptStaff.firstOrNull { it.id == dept.headEmployeeId }
            ?: deptStaff.firstOrNull { it.departmentId == departmentId }
            ?: deptStaff.firstOrNull { it.id == "emp_coo" }
            ?: return@runCatching

        val routes = modelResolver.resolveForEmployee(responder.id)
        if (routes.primary == null && routes.fallback == null) {
            return@runCatching
        }

        val channelHistory = database.collaborationDao().getMessages(MessageScope.CHANNEL, departmentId)
            .takeLast(10)
        val handbook = organizationRepository.getCompanyHandbook()
        val sysPrompt = buildString {
            appendLine("## Company Handbook")
            appendLine(handbook.trim())
            appendLine()
            appendLine("## Department Channel: ${dept.name} (${dept.nameAr})")
            appendLine(responder.rolePrompt.trim())
            appendLine("Reply concisely in language '$language' in character for your department.")
        }.trim()

        val msgs = listOf(ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(sysPrompt)))) +
            channelHistory.map { msg ->
                val role = if (msg.authorId == "chairman") MessageRole.USER else MessageRole.ASSISTANT
                ChatMessage(role, listOf(Part.Text(msg.content)))
            }

        val reply = executeSimplePrompt(responder.id, null, routes, msgs)
        if (reply.isNotBlank()) {
            database.collaborationDao().insertMessage(
                MessageEntity(
                    id = UUID.randomUUID().toString(),
                    scope = MessageScope.CHANNEL,
                    scopeId = departmentId,
                    authorId = responder.id,
                    content = reply,
                    createdAt = System.currentTimeMillis()
                )
            )
        }
    }

    private suspend fun runSpeakerTurn(
        project: ProjectEntity,
        meeting: MeetingEntity,
        round: Int,
        speaker: EmployeeEntity,
        handbook: String,
        compactedSummary: String?,
        recentMessages: List<MessageEntity>,
        mustChallengeLeadingIdea: Boolean
    ): MeetingTurnDto {
        val routes = resolveAnyRoute(speaker.id)
        val sysPrompt = buildString {
            appendLine("## Company Handbook")
            appendLine(handbook.trim())
            appendLine()
            appendLine("## Meeting Participant Role")
            appendLine(speaker.rolePrompt.trim())
            appendLine()
            appendLine("## Meeting Turn Instructions")
            appendLine("Meeting Type: ${meeting.type.name} | Round: $round | Language: ${project.language}")
            appendLine("Cite evidence from context or state unknowns. Adapt immediately to any [CHAIRMAN INTERJECTION].")
            if (mustChallengeLeadingIdea) {
                appendLine("MANDATORY CHALLENGE RULE: Critically challenge the leading idea/proposal with specific risks or counter-evidence and set \"challengesLeadingIdea\": true.")
            }
            appendLine("Output ONLY one valid JSON object:")
            appendLine("""{"position":"...","evidence":["..."],"challengesLeadingIdea":${mustChallengeLeadingIdea},"challengeTarget":"...","proposalOrAction":"..."}""")
        }.trim()

        val userPrompt = buildString {
            appendLine("Agenda: ${meeting.agenda}")
            if (!compactedSummary.isNullOrBlank()) {
                appendLine("Compacted Prior Rounds:\n$compactedSummary")
            }
            appendLine("Recent Transcript:")
            recentMessages.forEach { msg ->
                appendLine("- ${msg.authorId}: ${msg.content}")
            }
        }.trim()

        val raw = executeSimplePrompt(
            employeeId = speaker.id,
            projectId = project.id,
            routes = routes,
            messages = listOf(
                ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(sysPrompt))),
                ChatMessage(MessageRole.USER, listOf(Part.Text(userPrompt)))
            ),
            jsonMode = true
        )
        return parseJsonObject<MeetingTurnDto>(raw)?.let { dto ->
            if (mustChallengeLeadingIdea && !dto.challengesLeadingIdea) {
                dto.copy(challengesLeadingIdea = true)
            } else dto
        } ?: MeetingTurnDto(
            position = raw.ifBlank { "Reviewed agenda items for ${speaker.title}." },
            challengesLeadingIdea = mustChallengeLeadingIdea,
            challengeTarget = if (mustChallengeLeadingIdea) "Leading proposal" else ""
        )
    }

    private suspend fun castParticipantVote(
        project: ProjectEntity,
        meeting: MeetingEntity,
        round: Int,
        voter: EmployeeEntity,
        compactedSummary: String?,
        recentMessages: List<MessageEntity>
    ): MeetingVoteDto {
        val routes = resolveAnyRoute(voter.id)
        val sysPrompt = """
You are ${voter.name} (${voter.title}). Cast your round-$round vote on agenda '${meeting.agenda}'.
Respond ONLY with JSON: {"option":"OPTION_CODE","rationale":"short evidence-based rationale"}
""".trim()
        val userPrompt = buildString {
            if (!compactedSummary.isNullOrBlank()) appendLine("Prior Summary: $compactedSummary")
            recentMessages.takeLast(8).forEach { appendLine("- ${it.authorId}: ${it.content}") }
        }.trim()

        val raw = executeSimplePrompt(
            employeeId = voter.id,
            projectId = project.id,
            routes = routes.copy(temperature = 0.1),
            messages = listOf(
                ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(sysPrompt))),
                ChatMessage(MessageRole.USER, listOf(Part.Text(userPrompt)))
            ),
            jsonMode = true
        )
        return parseJsonObject<MeetingVoteDto>(raw) ?: MeetingVoteDto(
            option = "PROCEED_WITH_CONTROLS",
            rationale = raw.take(160).ifBlank { "Aligned with round $round discussion." }
        )
    }

    private suspend fun compactRoundWithUtilityModel(
        project: ProjectEntity,
        meeting: MeetingEntity,
        round: Int,
        messages: List<MessageEntity>,
        votes: List<VoteEntity>,
        fallbackEmployee: EmployeeEntity
    ): String {
        val routes = resolveUtilityOrFallbackRoute(fallbackEmployee.id)
        val transcript = buildString {
            if (!meeting.summaryCompaction.isNullOrBlank()) {
                appendLine("Existing Summary:\n${meeting.summaryCompaction}")
            }
            appendLine("Round $round Messages:")
            messages.takeLast(10).forEach { appendLine("- ${it.authorId}: ${it.content.take(300)}") }
            appendLine("Round $round Votes:")
            votes.forEach { appendLine("- ${it.employeeId} voted ${it.option}: ${it.rationale}") }
        }.trim()

        val summary = executeSimplePrompt(
            employeeId = fallbackEmployee.id,
            projectId = project.id,
            routes = routes,
            messages = listOf(
                ChatMessage(
                    MessageRole.SYSTEM,
                    listOf(Part.Text("Compact the meeting round preserving exact decisions, numbers, participant names, Chairman directives, and open questions."))
                ),
                ChatMessage(MessageRole.USER, listOf(Part.Text(transcript.take(5000))))
            )
        )
        return summary.ifBlank { "Round $round completed with ${votes.size} votes." }
    }

    private suspend fun generateMinutes(
        project: ProjectEntity,
        meeting: MeetingEntity,
        facilitator: EmployeeEntity,
        activeEmployees: List<EmployeeEntity>,
        roundsExecuted: Int,
        consensusOption: String?,
        messages: List<MessageEntity>,
        votes: List<VoteEntity>
    ): MeetingMinutesDto {
        val routes = resolveAnyRoute(facilitator.id)
        val staffRoster = activeEmployees.joinToString(", ") { "${it.id}(${it.departmentId})" }
        val sysPrompt = """
You are meeting facilitator ${facilitator.name}. Produce final meeting minutes strictly in JSON matching:
{
  "summary": "concise executive summary",
  "decisions": ["string"],
  "openRisks": ["string"],
  "actionItems": [{"title":"string","description":"string","departmentId":"string","ownerId":"string","reviewerId":"string","riskLevel":"LOW|MEDIUM|HIGH","acceptanceCriteria":"string"}],
  "totalRounds": $roundsExecuted,
  "consensusOption": ${consensusOption?.let { "\"$it\"" } ?: "null"}
}
Active staff roster: $staffRoster
""".trim()

        val userPrompt = buildString {
            appendLine("Project: ${project.title} (${project.language}) | Agenda: ${meeting.agenda}")
            if (!meeting.summaryCompaction.isNullOrBlank()) {
                appendLine("Compacted Rounds:\n${meeting.summaryCompaction}")
            }
            appendLine("Votes (${votes.size}): ${votes.joinToString("; ") { "${it.employeeId}=${it.option}" }}")
            val interjections = messages.filter { it.authorId == "chairman" }
            if (interjections.isNotEmpty()) {
                appendLine("Chairman Interjections (MUST BE REFLECTED IN DECISIONS/ACTIONS):")
                interjections.forEach { appendLine("- ${it.content}") }
            }
        }.trim()

        val raw = executeSimplePrompt(
            employeeId = facilitator.id,
            projectId = project.id,
            routes = routes.copy(temperature = 0.1),
            messages = listOf(
                ChatMessage(MessageRole.SYSTEM, listOf(Part.Text(sysPrompt))),
                ChatMessage(MessageRole.USER, listOf(Part.Text(userPrompt)))
            ),
            jsonMode = true
        )
        return parseJsonObject<MeetingMinutesDto>(raw)?.copy(
            totalRounds = roundsExecuted,
            consensusOption = consensusOption
        ) ?: MeetingMinutesDto(
            summary = meeting.summaryCompaction ?: "Meeting completed.",
            decisions = listOf("Proceed according to compacted round summary."),
            openRisks = emptyList(),
            actionItems = emptyList(),
            totalRounds = roundsExecuted,
            consensusOption = consensusOption
        )
    }

    private suspend fun executeSimplePrompt(
        employeeId: String,
        projectId: String?,
        routes: ResolvedEmployeeRoutes,
        messages: List<ChatMessage>,
        jsonMode: Boolean = false
    ): String {
        val sb = StringBuilder()
        var inTok = 0
        var outTok = 0
        var cost = 0.0
        var activeRoute: ModelRoute? = routes.primary ?: routes.fallback

        fallbackExecutor.execute(
            routes = routes,
            requestFactory = { r ->
                LlmRequest(model = r.modelId, messages = messages, temperature = routes.temperature, jsonMode = jsonMode)
            },
            onRouteActivated = { r, _ -> activeRoute = r }
        ).collect { ev ->
            when (ev) {
                is StreamEvent.TextDelta -> sb.append(ev.text)
                is StreamEvent.Usage -> {
                    inTok = ev.inTokens
                    outTok = ev.outTokens
                    cost = ev.costUsd
                }
                else -> Unit
            }
        }
        if (inTok > 0 || outTok > 0 || cost > 0.0) {
            activeRoute?.let { r ->
                providerRepository.recordUsage(
                    employeeId = employeeId,
                    projectId = projectId,
                    providerId = r.providerId,
                    model = r.modelId,
                    inTokens = inTok,
                    outTokens = outTok,
                    costUsd = cost
                )
            }
        }
        return sb.toString().trim()
    }

    private suspend fun resolveAnyRoute(employeeId: String): ResolvedEmployeeRoutes {
        val own = modelResolver.resolveForEmployee(employeeId)
        if (own.primary != null || own.fallback != null) return own
        val active = organizationRepository.observeEmployees().first().filter { it.status == EmployeeStatus.ACTIVE }
        return active.firstNotNullOfOrNull { emp ->
            modelResolver.resolveForEmployee(emp.id).takeIf { it.primary != null || it.fallback != null }
        } ?: throw IllegalStateException("No enabled LLM provider/model configured for meetings.")
    }

    private suspend fun resolveUtilityOrFallbackRoute(fallbackEmployeeId: String): ResolvedEmployeeRoutes {
        val util = providerRepository.observeUtilityModel().first()
        val uProv = util.providerId?.trim().orEmpty()
        val uModel = util.modelId?.trim().orEmpty()
        val fallback = resolveAnyRoute(fallbackEmployeeId)
        return if (uProv.isNotEmpty() && uModel.isNotEmpty()) {
            ResolvedEmployeeRoutes(
                primary = ModelRoute(uProv, uModel),
                fallback = fallback.primary ?: fallback.fallback,
                temperature = 0.1
            )
        } else fallback.copy(temperature = 0.1)
    }

    private inline fun <reified T> parseJsonObject(raw: String): T? {
        val cleaned = raw.trim()
            .removePrefix("```json")
            .removePrefix("```")
            .removeSuffix("```")
            .trim()
        val start = cleaned.indexOf('{')
        val end = cleaned.lastIndexOf('}')
        if (start < 0 || end <= start) return null
        return runCatching { json.decodeFromString<T>(cleaned.substring(start, end + 1)) }.getOrNull()
    }
}
