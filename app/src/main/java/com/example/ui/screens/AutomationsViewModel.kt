// Ported/adapted from NousResearch/hermes-agent cron/scheduler.py & cron/jobs.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.ui.screens

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.room.entity.AutomationEntity
import com.example.data.room.entity.AutomationRunEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.repository.OrganizationRepository
import com.example.domain.usecases.NlScheduleParser
import com.example.domain.usecases.NlScheduleProposal
import com.example.service.AutomationScheduler
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

data class AutomationsUiState(
    val automations: List<AutomationEntity> = emptyList(),
    val runs: List<AutomationRunEntity> = emptyList(),
    val employees: List<EmployeeEntity> = emptyList(),
    val nlProposal: NlScheduleProposal? = null,
    val isParsingNl: Boolean = false
)

class AutomationsViewModel(
    private val automationScheduler: AutomationScheduler,
    organizationRepository: OrganizationRepository,
    private val nlScheduleParser: NlScheduleParser = NlScheduleParser()
) : ViewModel() {

    private val _events = MutableSharedFlow<String>()
    val events = _events.asSharedFlow()
    private val nlProposalFlow = MutableStateFlow<NlScheduleProposal?>(null)
    private val isParsingNlFlow = MutableStateFlow(false)

    val uiState: StateFlow<AutomationsUiState> = combine(
        automationScheduler.observeAutomations(),
        automationScheduler.observeAutomationRuns(100),
        organizationRepository.observeEmployees(),
        nlProposalFlow,
        isParsingNlFlow
    ) { autos, runs, employees, proposal, isParsing ->
        AutomationsUiState(
            automations = autos,
            runs = runs,
            employees = employees.filter { it.status == EmployeeStatus.ACTIVE },
            nlProposal = proposal,
            isParsingNl = isParsing
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AutomationsUiState()
    )

    fun parseNaturalLanguageSchedule(text: String) {
        viewModelScope.launch {
            isParsingNlFlow.value = true
            try {
                val res = nlScheduleParser.parse(text)
                res.fold(
                    onSuccess = { nlProposalFlow.value = it },
                    onFailure = { _events.emit(it.message ?: "Could not parse schedule") }
                )
            } finally {
                isParsingNlFlow.value = false
            }
        }
    }

    fun confirmNaturalLanguageProposal() {
        val proposal = nlProposalFlow.value ?: return
        nlProposalFlow.value = null
        createAutomation(
            title = proposal.title,
            prompt = proposal.prompt,
            scheduleKind = proposal.scheduleKind,
            intervalHours = proposal.intervalHours,
            deliveryTarget = proposal.deliveryTarget,
            targetEmployeeId = uiState.value.employees.firstOrNull { it.id == "emp_coo" }?.id
                ?: uiState.value.employees.firstOrNull()?.id
        )
    }

    fun dismissNaturalLanguageProposal() {
        nlProposalFlow.value = null
    }

    fun createAutomation(
        title: String,
        prompt: String,
        scheduleKind: String,
        intervalHours: Int,
        deliveryTarget: String,
        targetEmployeeId: String?
    ) {
        viewModelScope.launch {
            val res = automationScheduler.createAutomation(
                title = title,
                prompt = prompt,
                scheduleKind = scheduleKind,
                intervalHours = intervalHours,
                deliveryTarget = deliveryTarget,
                targetEmployeeId = targetEmployeeId
            )
            _events.emit(
                res.fold(
                    onSuccess = { "Scheduled '${it.title}' (every ${it.intervalHours}h -> ${it.deliveryTarget})" },
                    onFailure = { it.message ?: "Failed to create schedule" }
                )
            )
        }
    }

    fun toggleAutomation(id: String, enabled: Boolean) {
        viewModelScope.launch {
            automationScheduler.toggleAutomation(id, enabled)
        }
    }

    fun runNow(id: String) {
        viewModelScope.launch {
            automationScheduler.runNow(id)
            _events.emit("Triggered background WorkManager execution.")
        }
    }

    fun deleteAutomation(id: String) {
        viewModelScope.launch {
            automationScheduler.deleteAutomation(id)
            _events.emit("Automation deleted.")
        }
    }
}
