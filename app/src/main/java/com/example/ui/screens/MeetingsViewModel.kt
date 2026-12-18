package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.dao.CollaborationDao
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.MeetingEntity
import com.example.data.room.entity.MessageEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.VoteEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.MeetingType
import com.example.domain.models.MessageScope
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProjectRepository
import com.example.domain.usecases.MeetingEngine
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class MeetingsUiState(
    val projects: List<ProjectEntity> = emptyList(),
    val selectedProjectId: String? = null,
    val meetings: List<MeetingEntity> = emptyList(),
    val selectedMeeting: MeetingEntity? = null,
    val meetingMessages: List<MessageEntity> = emptyList(),
    val meetingVotes: List<VoteEntity> = emptyList(),
    val departments: List<DepartmentEntity> = emptyList(),
    val activeEmployees: List<EmployeeEntity> = emptyList(),
    val selectedDepartmentId: String = "dept_exec",
    val channelMessages: List<MessageEntity> = emptyList(),
    val opsMessages: List<MessageEntity> = emptyList(),
    val isBusy: Boolean = false
)

@OptIn(ExperimentalCoroutinesApi::class)
class MeetingsViewModel(
    private val collaborationDao: CollaborationDao,
    private val organizationRepository: OrganizationRepository,
    private val projectRepository: ProjectRepository,
    private val meetingEngine: MeetingEngine
) : ViewModel() {

    private val selectedProjectId = MutableStateFlow<String?>(null)
    private val selectedMeetingId = MutableStateFlow<String?>(null)
    private val selectedDepartmentId = MutableStateFlow("dept_exec")
    private val isBusy = MutableStateFlow(false)
    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()

    private val meetingDetailFlow = selectedMeetingId.flatMapLatest { id ->
        if (id.isNullOrBlank()) {
            flowOf(Triple<MeetingEntity?, List<MessageEntity>, List<VoteEntity>>(null, emptyList(), emptyList()))
        } else {
            combine(
                collaborationDao.observeMeeting(id),
                collaborationDao.observeMessages(MessageScope.MEETING, id),
                collaborationDao.observeVotes(id)
            ) { mtg, msgs, votes -> Triple(mtg, msgs, votes) }
        }
    }

    private val channelFlow = selectedDepartmentId.flatMapLatest { deptId ->
        collaborationDao.observeMessages(MessageScope.CHANNEL, deptId)
    }

    private val baseDataFlow = combine(
        projectRepository.observeProjects(),
        collaborationDao.observeAllMeetings(),
        organizationRepository.observeDepartments(),
        organizationRepository.observeEmployees(),
        collaborationDao.observeAllMessagesByScope(MessageScope.OPS, 150)
    ) { projects, meetings, depts, employees, opsMsgs ->
        BaseCollabState(
            projects = projects,
            meetings = meetings,
            departments = depts,
            activeEmployees = employees.filter { it.status == EmployeeStatus.ACTIVE },
            opsMessages = opsMsgs
        )
    }

    val uiState: StateFlow<MeetingsUiState> = combine(
        baseDataFlow,
        meetingDetailFlow,
        channelFlow,
        selectedProjectId,
        combine(selectedDepartmentId, isBusy) { d, b -> d to b }
    ) { base, detail, chMsgs, selProjId, deptAndBusy ->
        val activeProjId = selProjId ?: base.projects.firstOrNull()?.id
        val fallbackMeeting = base.meetings.firstOrNull()
        val chosenMeeting = detail.first ?: fallbackMeeting
        MeetingsUiState(
            projects = base.projects,
            selectedProjectId = activeProjId,
            meetings = base.meetings,
            selectedMeeting = chosenMeeting,
            meetingMessages = if (detail.first != null) detail.second else emptyList(),
            meetingVotes = if (detail.first != null) detail.third else emptyList(),
            departments = base.departments,
            activeEmployees = base.activeEmployees,
            selectedDepartmentId = deptAndBusy.first,
            channelMessages = chMsgs,
            opsMessages = base.opsMessages,
            isBusy = deptAndBusy.second
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = MeetingsUiState()
    )

    private data class BaseCollabState(
        val projects: List<ProjectEntity>,
        val meetings: List<MeetingEntity>,
        val departments: List<DepartmentEntity>,
        val activeEmployees: List<EmployeeEntity>,
        val opsMessages: List<MessageEntity>
    )

    fun selectProject(projectId: String) {
        selectedProjectId.value = projectId
    }

    fun selectMeeting(meetingId: String) {
        selectedMeetingId.value = meetingId
    }

    fun selectDepartment(departmentId: String) {
        selectedDepartmentId.value = departmentId
    }

    fun startMeeting(
        projectId: String,
        type: MeetingType,
        agenda: String,
        participantIds: List<String>
    ) {
        viewModelScope.launch {
            isBusy.value = true
            meetingEngine.createAndRunMeeting(projectId, type, agenda, participantIds)
                .onSuccess { meetingId ->
                    selectedMeetingId.value = meetingId
                    _events.emit("Meeting completed with votes & minutes.")
                }
                .onFailure { ex ->
                    _events.emit(ex.message ?: "Failed to run meeting")
                }
            isBusy.value = false
        }
    }

    fun interjectInMeeting(meetingId: String, text: String) {
        viewModelScope.launch {
            isBusy.value = true
            meetingEngine.interjectInMeeting(meetingId, text, triggerAdaptiveResponse = true)
                .onSuccess { _events.emit("Chairman directive sent to meeting participants.") }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to interject") }
            isBusy.value = false
        }
    }

    fun convertActionItems(meetingId: String) {
        viewModelScope.launch {
            isBusy.value = true
            meetingEngine.convertActionItemsToTasks(meetingId)
                .onSuccess { summary -> _events.emit(summary) }
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to convert action items") }
            isBusy.value = false
        }
    }

    fun sendChannelMessage(departmentId: String, text: String, languageCode: String) {
        viewModelScope.launch {
            isBusy.value = true
            meetingEngine.sendChannelMessage(departmentId, text, languageCode)
                .onFailure { ex -> _events.emit(ex.message ?: "Failed to post to channel") }
            isBusy.value = false
        }
    }
}
