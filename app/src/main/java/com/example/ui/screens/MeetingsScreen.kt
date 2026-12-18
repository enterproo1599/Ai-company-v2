package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AssignmentTurnedIn
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.HowToVote
import androidx.compose.material.icons.outlined.NotificationsActive
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.MeetingType
import com.example.domain.usecases.MeetingMinutesDto
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.flow.Flow
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val meetingJson = Json { ignoreUnknownKeys = true; isLenient = true }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun MeetingsScreen(
    strings: AppStrings,
    language: AppLanguage,
    uiState: MeetingsUiState,
    events: Flow<String>,
    onSelectMeeting: (String) -> Unit,
    onSelectDepartment: (String) -> Unit,
    onStartMeeting: (String, MeetingType, String, List<String>) -> Unit,
    onInterjectInMeeting: (String, String) -> Unit,
    onConvertActionItems: (String) -> Unit,
    onSendChannelMessage: (String, String, String) -> Unit,
    onOpenDm: (String) -> Unit
) {
    val semantic = LocalSemanticColors.current
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(events) {
        events.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    var subTab by remember { mutableIntStateOf(0) }
    var showNewMeetingDialog by remember { mutableStateOf(false) }
    var interjectText by remember { mutableStateOf("") }
    var channelInput by remember { mutableStateOf("") }

    val employeesById = remember(uiState.activeEmployees) {
        uiState.activeEmployees.associateBy { it.id }
    }

    LaunchedEffect(uiState.selectedMeeting?.id) {
        val current = uiState.selectedMeeting
        if (current != null && uiState.meetingMessages.isEmpty() && uiState.meetings.any { it.id == current.id }) {
            onSelectMeeting(current.id)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_meetings")
    ) {
        Column(modifier = Modifier.fillMaxSize()) {
            val subTabs = listOf(
                strings.meetingsTabMeetings,
                strings.meetingsTabChannels,
                strings.meetingsTabOpsRoom
            )
            TabRow(selectedTabIndex = subTab) {
                subTabs.forEachIndexed { idx, label ->
                    Tab(
                        selected = subTab == idx,
                        onClick = { subTab = idx },
                        text = { Text(label, maxLines = 1) },
                        modifier = Modifier.testTag("meetings_subtab_$idx")
                    )
                }
            }

            when (subTab) {
                0 -> {
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Button(
                                    onClick = { showNewMeetingDialog = true },
                                    enabled = !uiState.isBusy && uiState.projects.isNotEmpty(),
                                    modifier = Modifier.testTag("start_meeting_btn")
                                ) {
                                    if (uiState.isBusy) {
                                        CircularProgressIndicator(Modifier.size(16.dp), color = MaterialTheme.colorScheme.onPrimary)
                                    } else {
                                        Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(strings.startMeetingBtn)
                                    }
                                }
                            }
                        }

                        if (uiState.meetings.isEmpty()) {
                            item {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(
                                        modifier = Modifier.padding(20.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Outlined.Groups, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                                        Text(strings.meetingsEmptyTitle, style = MaterialTheme.typography.titleMedium)
                                        Text(
                                            strings.meetingsEmptySubtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            item {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .horizontalScroll(rememberScrollState()),
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    uiState.meetings.forEach { mtg ->
                                        FilterChip(
                                            selected = mtg.id == uiState.selectedMeeting?.id,
                                            onClick = { onSelectMeeting(mtg.id) },
                                            label = { Text("${mtg.type.name}: ${mtg.agenda.take(22)}") },
                                            modifier = Modifier.testTag("meeting_chip_${mtg.id}")
                                        )
                                    }
                                }
                            }

                            val activeMeeting = uiState.selectedMeeting
                            if (activeMeeting != null) {
                                item {
                                    Card(
                                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.SpaceBetween,
                                                verticalAlignment = Alignment.CenterVertically
                                            ) {
                                                Text(activeMeeting.agenda, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                                                Surface(
                                                    color = if (activeMeeting.status == "COMPLETED") semantic.healthy else semantic.warning,
                                                    shape = MaterialTheme.shapes.small
                                                ) {
                                                    Text(
                                                        text = activeMeeting.status,
                                                        style = MaterialTheme.typography.labelSmall,
                                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                                    )
                                                }
                                            }
                                            Text(
                                                text = "${activeMeeting.type.name} • ${activeMeeting.projectId}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }

                                if (!activeMeeting.summaryCompaction.isNullOrBlank()) {
                                    item {
                                        Card(
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("meeting_compaction_card")
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                                Text(strings.meetingCompactionTitle, style = MaterialTheme.typography.labelLarge)
                                                Text(activeMeeting.summaryCompaction, style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                }

                                if (uiState.meetingVotes.isNotEmpty()) {
                                    item {
                                        Card(
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("meeting_votes_card")
                                        ) {
                                            Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Row(verticalAlignment = Alignment.CenterVertically) {
                                                    Icon(Icons.Outlined.HowToVote, null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(strings.meetingVotesTitle, style = MaterialTheme.typography.labelLarge)
                                                }
                                                uiState.meetingVotes.forEach { v ->
                                                    val voter = employeesById[v.employeeId]?.name ?: v.employeeId
                                                    Text(
                                                        text = "R${v.round} • $voter -> ${v.option}: ${v.rationale}",
                                                        style = MaterialTheme.typography.bodySmall
                                                    )
                                                }
                                            }
                                        }
                                    }
                                }

                                val minutes = activeMeeting.minutesJson?.let { raw ->
                                    runCatching { meetingJson.decodeFromString<MeetingMinutesDto>(raw) }.getOrNull()
                                }
                                if (minutes != null) {
                                    item {
                                        Card(
                                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("meeting_minutes_card")
                                        ) {
                                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                                Text(strings.meetingMinutesTitle, style = MaterialTheme.typography.titleSmall)
                                                Text(minutes.summary, style = MaterialTheme.typography.bodySmall)
                                                if (minutes.decisions.isNotEmpty()) {
                                                    Text("Decisions:", style = MaterialTheme.typography.labelMedium)
                                                    minutes.decisions.forEach { d ->
                                                        Text("• $d", style = MaterialTheme.typography.bodySmall)
                                                    }
                                                }
                                                if (minutes.openRisks.isNotEmpty()) {
                                                    Text("Open Risks:", style = MaterialTheme.typography.labelMedium, color = semantic.warning)
                                                    minutes.openRisks.forEach { r ->
                                                        Text("• $r", style = MaterialTheme.typography.bodySmall)
                                                    }
                                                }
                                                if (minutes.actionItems.isNotEmpty()) {
                                                    Text("Action Items (${minutes.actionItems.size}):", style = MaterialTheme.typography.labelMedium)
                                                    minutes.actionItems.forEach { item ->
                                                        Text(
                                                            text = "• ${item.title} (${item.ownerId.ifBlank { "unassigned" }} • ${item.riskLevel})",
                                                            style = MaterialTheme.typography.bodySmall
                                                        )
                                                    }
                                                    Spacer(Modifier.height(4.dp))
                                                    OutlinedButton(
                                                        onClick = { onConvertActionItems(activeMeeting.id) },
                                                        enabled = !uiState.isBusy,
                                                        modifier = Modifier.testTag("convert_action_items_btn")
                                                    ) {
                                                        Icon(Icons.Outlined.AssignmentTurnedIn, null, Modifier.size(18.dp))
                                                        Spacer(Modifier.width(6.dp))
                                                        Text(strings.meetingConvertActionsBtn)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }

                                // Transcript messages
                                items(uiState.meetingMessages, key = { it.id }) { msg ->
                                    val isChairman = msg.authorId == "chairman"
                                    val authorName = if (isChairman) strings.chairmanRole else (employeesById[msg.authorId]?.name ?: msg.authorId)
                                    Card(
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isChairman) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surface
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(authorName, style = MaterialTheme.typography.labelMedium)
                                            Text(msg.content, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }

                                // Chairman Interjection bar
                                item {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        OutlinedTextField(
                                            value = interjectText,
                                            onValueChange = { interjectText = it },
                                            label = { Text(strings.meetingInterjectHint) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .testTag("meeting_interject_input")
                                        )
                                        Button(
                                            onClick = {
                                                val txt = interjectText.trim()
                                                if (txt.isNotEmpty()) {
                                                    onInterjectInMeeting(activeMeeting.id, txt)
                                                    interjectText = ""
                                                }
                                            },
                                            enabled = !uiState.isBusy && interjectText.isNotBlank(),
                                            modifier = Modifier.testTag("meeting_interject_btn")
                                        ) {
                                            Text(strings.meetingInterjectBtn)
                                        }
                                    }
                                }
                            }
                        }
                        item { Spacer(Modifier.height(20.dp)) }
                    }
                }

                1 -> {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            uiState.departments.forEach { dept ->
                                val label = if (language == AppLanguage.AR) dept.nameAr else dept.name
                                FilterChip(
                                    selected = dept.id == uiState.selectedDepartmentId,
                                    onClick = { onSelectDepartment(dept.id) },
                                    label = { Text("#$label") },
                                    modifier = Modifier.testTag("channel_chip_${dept.id}")
                                )
                            }
                        }

                        // Quick 1-on-1 DM chips
                        Text(strings.quickDmLabel, style = MaterialTheme.typography.labelMedium)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            uiState.activeEmployees.forEach { emp ->
                                val label = if (language == AppLanguage.AR) emp.nameAr else emp.name
                                FilterChip(
                                    selected = false,
                                    onClick = { onOpenDm(emp.id) },
                                    leadingIcon = { Icon(Icons.Outlined.Chat, null, Modifier.size(14.dp)) },
                                    label = { Text(label) },
                                    modifier = Modifier.testTag("quick_dm_${emp.id}")
                                )
                            }
                        }

                        LazyColumn(
                            modifier = Modifier
                                .weight(1f)
                                .fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (uiState.channelMessages.isEmpty()) {
                                item {
                                    Text(
                                        text = strings.dmEmptyHint,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            } else {
                                items(uiState.channelMessages, key = { it.id }) { msg ->
                                    val isChairman = msg.authorId == "chairman"
                                    val author = if (isChairman) strings.chairmanRole else (employeesById[msg.authorId]?.name ?: msg.authorId)
                                    Card(
                                        colors = CardDefaults.cardColors(
                                            containerColor = if (isChairman) MaterialTheme.colorScheme.primaryContainer
                                            else MaterialTheme.colorScheme.surface
                                        ),
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                            Text(author, style = MaterialTheme.typography.labelMedium)
                                            Text(msg.content, style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedTextField(
                                value = channelInput,
                                onValueChange = { channelInput = it },
                                placeholder = { Text(strings.channelInputHint) },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("channel_message_input")
                            )
                            IconButton(
                                onClick = {
                                    val txt = channelInput.trim()
                                    if (txt.isNotEmpty()) {
                                        onSendChannelMessage(uiState.selectedDepartmentId, txt, language.code)
                                        channelInput = ""
                                    }
                                },
                                enabled = !uiState.isBusy && channelInput.isNotBlank(),
                                modifier = Modifier.testTag("channel_send_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = strings.playgroundSendBtn)
                            }
                        }
                    }
                }

                2 -> {
                    val dateFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }
                    LazyColumn(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(16.dp)
                            .testTag("ops_room_list"),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (uiState.opsMessages.isEmpty()) {
                            item {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(24.dp),
                                    horizontalAlignment = Alignment.CenterHorizontally,
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Icon(Icons.Outlined.NotificationsActive, null, Modifier.size(32.dp), tint = MaterialTheme.colorScheme.primary)
                                    Text(strings.opsRoomEmptyHint, style = MaterialTheme.typography.bodySmall)
                                }
                            }
                        } else {
                            items(uiState.opsMessages, key = { it.id }) { msg ->
                                val author = employeesById[msg.authorId]?.name ?: msg.authorId
                                val isAlert = msg.content.contains("BLOCKED") || msg.content.contains("REWORK") || msg.content.contains("Budget")
                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = if (isAlert) semantic.warning.copy(alpha = 0.14f)
                                        else MaterialTheme.colorScheme.surface
                                    ),
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("$author • ${msg.scopeId}", style = MaterialTheme.typography.labelMedium)
                                            Text(
                                                text = dateFmt.format(Date(msg.createdAt)),
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                        Text(msg.content, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }

    if (showNewMeetingDialog) {
        StartMeetingDialog(
            strings = strings,
            projects = uiState.projects,
            defaultProjectId = uiState.selectedProjectId ?: uiState.projects.firstOrNull()?.id.orEmpty(),
            activeEmployees = uiState.activeEmployees,
            onDismiss = { showNewMeetingDialog = false },
            onStart = { projId, type, agenda, parts ->
                onStartMeeting(projId, type, agenda, parts)
                showNewMeetingDialog = false
            }
        )
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun StartMeetingDialog(
    strings: AppStrings,
    projects: List<com.example.data.room.entity.ProjectEntity>,
    defaultProjectId: String,
    activeEmployees: List<EmployeeEntity>,
    onDismiss: () -> Unit,
    onStart: (String, MeetingType, String, List<String>) -> Unit
) {
    var projectId by remember { mutableStateOf(defaultProjectId) }
    var type by remember { mutableStateOf(MeetingType.Kickoff) }
    var agenda by remember { mutableStateOf("") }
    val selectedParticipants = remember {
        mutableStateListOf<String>().apply {
            activeEmployees.take(4).forEach { add(it.id) }
        }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.startMeetingBtn) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                if (projects.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        projects.forEach { p ->
                            FilterChip(
                                selected = p.id == projectId,
                                onClick = { projectId = p.id },
                                label = { Text(p.title.take(18)) }
                            )
                        }
                    }
                }
                Text(strings.meetingTypeLabel, style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    MeetingType.entries.forEach { t ->
                        FilterChip(
                            selected = type == t,
                            onClick = { type = t },
                            label = { Text(t.name) }
                        )
                    }
                }
                OutlinedTextField(
                    value = agenda,
                    onValueChange = { agenda = it },
                    label = { Text(strings.meetingAgendaLabel) },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(strings.meetingParticipantsLabel, style = MaterialTheme.typography.labelMedium)
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    activeEmployees.take(8).forEach { emp ->
                        val checked = emp.id in selectedParticipants
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    if (checked) {
                                        if (selectedParticipants.size > 3) selectedParticipants.remove(emp.id)
                                    } else {
                                        if (selectedParticipants.size < 6) selectedParticipants.add(emp.id)
                                    }
                                },
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(
                                checked = checked,
                                onCheckedChange = null
                            )
                            Text("${emp.name} (${emp.title.take(24)})", style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onStart(projectId, type, agenda.trim(), selectedParticipants.toList()) },
                enabled = agenda.isNotBlank() && projectId.isNotBlank()
            ) {
                Text(strings.startMeetingBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancelBtn)
            }
        }
    )
}
