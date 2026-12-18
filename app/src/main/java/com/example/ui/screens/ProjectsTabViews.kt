package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.ArrowForward
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.ChangeRequestEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.TaskDependencyEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.ApprovalStatus
import com.example.domain.models.ChangeRequestImpactDto
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import com.example.domain.usecases.PlanValidator
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.serialization.json.Json
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun KanbanBoardSection(
    strings: AppStrings,
    tasks: List<TaskEntity>,
    dependencies: List<TaskDependencyEntity>,
    employeesById: Map<String, EmployeeEntity>,
    onUnblockTask: (String) -> Unit = {},
    onOpenTaskResult: (String) -> Unit = {}
) {
    val semantic = LocalSemanticColors.current
    val depsByTask = remember(dependencies) { dependencies.groupBy { it.taskId } }
    val grouped = remember(tasks) { tasks.groupBy { it.status } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("kanban_board_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        TaskStatus.entries.forEach { status ->
            val columnTasks = grouped[status].orEmpty()
            val badgeColor = when (status) {
                TaskStatus.Done -> semantic.healthy
                TaskStatus.InProgress, TaskStatus.InReview -> MaterialTheme.colorScheme.primaryContainer
                TaskStatus.Rework -> semantic.warning
                TaskStatus.Blocked -> semantic.danger
                TaskStatus.Backlog -> MaterialTheme.colorScheme.surfaceVariant
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("kanban_column_${status.name}")
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(text = status.name, style = MaterialTheme.typography.titleSmall)
                        Surface(color = badgeColor, shape = MaterialTheme.shapes.small) {
                            Text(
                                text = "${columnTasks.size}",
                                style = MaterialTheme.typography.labelSmall,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }

                    if (columnTasks.isEmpty()) {
                        Text(
                            text = "—",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        columnTasks.forEach { task ->
                            val ownerName = task.ownerId?.let { employeesById[it]?.name ?: it } ?: "Unassigned"
                            val reviewerName = task.reviewerId?.let { employeesById[it]?.name ?: it } ?: "Unassigned"
                            val taskDeps = depsByTask[task.id].orEmpty()
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("kanban_task_${task.id}")
                            ) {
                                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(text = task.title, style = MaterialTheme.typography.labelLarge)
                                        Text(text = task.riskLevel.name, style = MaterialTheme.typography.labelSmall)
                                    }
                                    Text(
                                        text = "${strings.planOwnerLabel}: $ownerName • ${strings.planReviewerLabel}: $reviewerName",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    if (taskDeps.isNotEmpty()) {
                                        Text(
                                            text = "${strings.planDepsDependsOnLabel}: ${taskDeps.joinToString(", ") { it.dependsOnTaskId }}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                    if (!task.blockedReason.isNullOrBlank()) {
                                        Text(
                                            text = "${strings.taskBlockedLabel}: ${task.blockedReason}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = semantic.danger
                                        )
                                    }
                                    if (task.status == TaskStatus.Blocked) {
                                        OutlinedButton(
                                            onClick = { onUnblockTask(task.id) },
                                            modifier = Modifier.testTag("unblock_task_${task.id}")
                                        ) {
                                            Text(strings.taskUnblockRetryBtn)
                                        }
                                    }
                                    TextButton(
                                        onClick = { onOpenTaskResult(task.id) },
                                        modifier = Modifier.testTag("open_task_result_kanban_${task.id}")
                                    ) {
                                        Text(strings.viewResultBtn)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun TimelineSection(
    strings: AppStrings,
    project: ProjectEntity,
    tasks: List<TaskEntity>,
    dependencies: List<TaskDependencyEntity>,
    employeesById: Map<String, EmployeeEntity>
) {
    val semantic = LocalSemanticColors.current
    val waves = remember(tasks, dependencies) {
        PlanValidator.computeTaskWaves(tasks, dependencies)
    }
    val dateFmt = remember { SimpleDateFormat("MMM d, HH:mm", Locale.getDefault()) }
    val doneCount = tasks.count { it.status == TaskStatus.Done }
    val progress = if (tasks.isEmpty()) 0f else doneCount.toFloat() / tasks.size.toFloat()

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("timeline_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Card(
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = strings.planTabTimeline, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = "$doneCount / ${tasks.size} ${TaskStatus.Done.name}",
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                LinearProgressIndicator(
                    progress = { progress },
                    modifier = Modifier.fillMaxWidth()
                )
                Text(
                    text = "${strings.usageByProjectTitle}: \$${String.format(Locale.US, "%.3f", project.spentUsd)} / \$${String.format(Locale.US, "%.2f", project.budgetCapUsd)} • ${dateFmt.format(Date(project.createdAt))}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }

        if (waves.isEmpty()) {
            Text(
                text = "—",
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            waves.forEachIndexed { waveIdx, waveTasks ->
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("timeline_wave_$waveIdx")
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = "${strings.planDepsWaveLabel} ${waveIdx + 1}",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        waveTasks.forEach { task ->
                            val ownerName = task.ownerId?.let { employeesById[it]?.name ?: it } ?: "—"
                            val barColor = when (task.status) {
                                TaskStatus.Done -> semantic.healthy
                                TaskStatus.InProgress, TaskStatus.InReview -> MaterialTheme.colorScheme.primaryContainer
                                TaskStatus.Rework -> semantic.warning
                                TaskStatus.Blocked -> semantic.danger
                                TaskStatus.Backlog -> MaterialTheme.colorScheme.surfaceVariant
                            }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(
                                    modifier = Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = task.title,
                                            style = MaterialTheme.typography.labelLarge,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Surface(color = barColor, shape = MaterialTheme.shapes.small) {
                                            Text(
                                                text = task.status.name,
                                                style = MaterialTheme.typography.labelSmall,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Text(
                                        text = "${strings.planOwnerLabel}: $ownerName • Updated ${dateFmt.format(Date(task.updatedAt))}" +
                                            if (task.reworkCount > 0) " • Rework #${task.reworkCount}" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun DependencyDagSection(
    strings: AppStrings,
    tasks: List<TaskEntity>,
    dependencies: List<TaskDependencyEntity>
) {
    val waves = remember(tasks, dependencies) {
        PlanValidator.computeTaskWaves(tasks, dependencies)
    }
    val tasksById = remember(tasks) { tasks.associateBy { it.id } }
    val depsByTask = remember(dependencies) { dependencies.groupBy { it.taskId } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("dependency_dag_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        waves.forEachIndexed { waveIdx, waveTasks ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("dependency_wave_$waveIdx")
            ) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(
                        text = "${strings.planDepsWaveLabel} ${waveIdx + 1}",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    waveTasks.forEach { task ->
                        val preds = depsByTask[task.id].orEmpty()
                        Surface(
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(text = "${task.id}: ${task.title}", style = MaterialTheme.typography.labelLarge)
                                if (preds.isEmpty()) {
                                    Text(
                                        text = strings.planDepsNoEdges,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    preds.forEach { dep ->
                                        val predTitle = tasksById[dep.dependsOnTaskId]?.title ?: dep.dependsOnTaskId
                                        Row(verticalAlignment = Alignment.CenterVertically) {
                                            Text(
                                                text = "${dep.dependsOnTaskId} ($predTitle)",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.secondary
                                            )
                                            Icon(
                                                imageVector = Icons.Outlined.ArrowForward,
                                                contentDescription = null,
                                                modifier = Modifier
                                                    .padding(horizontal = 4.dp)
                                                    .size(14.dp)
                                            )
                                            Text(text = task.id, style = MaterialTheme.typography.labelSmall)
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ChangeRequestsSection(
    strings: AppStrings,
    planLocked: Boolean,
    changeRequests: List<ChangeRequestEntity>,
    approvals: List<ApprovalEntity>,
    onOpenNewChangeRequest: () -> Unit,
    onDecideChangeRequest: (String, Boolean) -> Unit
) {
    val semantic = LocalSemanticColors.current
    val json = remember { Json { ignoreUnknownKeys = true } }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("change_requests_section"),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        if (!planLocked) {
            Surface(
                color = MaterialTheme.colorScheme.surfaceVariant,
                shape = MaterialTheme.shapes.medium,
                modifier = Modifier.fillMaxWidth()
            ) {
                Text(
                    text = strings.crRequiresLockHint,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(14.dp)
                )
            }
        } else {
            Button(
                onClick = onOpenNewChangeRequest,
                modifier = Modifier.testTag("new_change_request_btn")
            ) {
                Icon(Icons.Outlined.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(modifier = Modifier.width(6.dp))
                Text(strings.crNewBtn)
            }
        }

        if (changeRequests.isEmpty()) {
            Text(
                text = strings.crEmptyLabel,
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        } else {
            changeRequests.forEach { cr ->
                val impactSummary = runCatching {
                    json.decodeFromString<ChangeRequestImpactDto>(cr.impactJson).summary
                }.getOrDefault(cr.impactJson)

                val statusColor = when (cr.status) {
                    ApprovalStatus.APPROVED -> semantic.healthy
                    ApprovalStatus.REJECTED -> semantic.danger
                    ApprovalStatus.PENDING -> semantic.warning
                }

                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("cr_card_${cr.id}")
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(text = cr.id, style = MaterialTheme.typography.labelMedium)
                            Surface(color = statusColor, shape = MaterialTheme.shapes.small) {
                                Text(
                                    text = cr.status.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                                )
                            }
                        }
                        Text(text = cr.description, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = impactSummary,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (cr.status == ApprovalStatus.PENDING) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                Button(
                                    onClick = { onDecideChangeRequest(cr.id, true) },
                                    modifier = Modifier.testTag("approve_cr_${cr.id}")
                                ) {
                                    Icon(Icons.Outlined.Check, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(strings.crApproveBtn)
                                }
                                OutlinedButton(
                                    onClick = { onDecideChangeRequest(cr.id, false) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.danger),
                                    modifier = Modifier.testTag("reject_cr_${cr.id}")
                                ) {
                                    Icon(Icons.Outlined.Close, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(strings.crRejectBtn)
                                }
                            }
                        }
                    }
                }
            }
        }

        if (approvals.isNotEmpty()) {
            Spacer(modifier = Modifier.height(6.dp))
            Text(text = strings.approvalsHistoryTitle, style = MaterialTheme.typography.titleSmall)
            approvals.forEach { approval ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = "${approval.kind.name} (${approval.refId})", style = MaterialTheme.typography.labelMedium)
                            if (!approval.note.isNullOrBlank()) {
                                Text(
                                    text = approval.note,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                        Text(text = approval.status.name, style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TaskEditDialog(
    strings: AppStrings,
    task: TaskEntity,
    activeEmployees: List<EmployeeEntity>,
    onDismiss: () -> Unit,
    onSave: (title: String, description: String, ownerId: String, reviewerId: String, riskLevel: RiskLevel, acceptanceCriteria: String) -> Unit
) {
    var title by remember(task) { mutableStateOf(task.title) }
    var description by remember(task) { mutableStateOf(task.description) }
    var acceptanceCriteria by remember(task) { mutableStateOf(task.acceptanceCriteria) }
    var riskLevel by remember(task) { mutableStateOf(task.riskLevel) }
    var ownerId by remember(task) { mutableStateOf(task.ownerId ?: activeEmployees.firstOrNull()?.id.orEmpty()) }
    var reviewerId by remember(task) { mutableStateOf(task.reviewerId ?: activeEmployees.firstOrNull { it.id != ownerId }?.id.orEmpty()) }

    var ownerMenuOpen by remember { mutableStateOf(false) }
    var reviewerMenuOpen by remember { mutableStateOf(false) }

    val ownerName = activeEmployees.firstOrNull { it.id == ownerId }?.name ?: ownerId
    val reviewerName = activeEmployees.firstOrNull { it.id == reviewerId }?.name ?: reviewerId
    val validForm = title.isNotBlank() && acceptanceCriteria.isNotBlank() && ownerId.isNotBlank() && reviewerId.isNotBlank() && ownerId != reviewerId

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.planEditTaskTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text(strings.planTitleLabel) },
                    modifier = Modifier.fillMaxWidth().testTag("edit_task_title_input")
                )
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(strings.planDescriptionLabel) },
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = acceptanceCriteria,
                    onValueChange = { acceptanceCriteria = it },
                    label = { Text(strings.planCriteriaLabel) },
                    modifier = Modifier.fillMaxWidth()
                )

                Text(text = strings.planRiskLabel, style = MaterialTheme.typography.labelMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    RiskLevel.entries.forEach { level ->
                        FilterChip(
                            selected = riskLevel == level,
                            onClick = { riskLevel = level },
                            label = { Text(level.name) }
                        )
                    }
                }

                Box {
                    OutlinedButton(
                        onClick = { ownerMenuOpen = true },
                        modifier = Modifier.fillMaxWidth().testTag("reassign_owner_btn")
                    ) {
                        Text("${strings.planOwnerLabel}: $ownerName")
                        Spacer(Modifier.weight(1f))
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = ownerMenuOpen, onDismissRequest = { ownerMenuOpen = false }) {
                        activeEmployees.forEach { emp ->
                            DropdownMenuItem(
                                text = { Text("${emp.name} (${emp.title})") },
                                onClick = {
                                    ownerId = emp.id
                                    if (reviewerId == emp.id) {
                                        reviewerId = activeEmployees.firstOrNull { it.id != emp.id }?.id.orEmpty()
                                    }
                                    ownerMenuOpen = false
                                }
                            )
                        }
                    }
                }

                Box {
                    OutlinedButton(
                        onClick = { reviewerMenuOpen = true },
                        modifier = Modifier.fillMaxWidth().testTag("reassign_reviewer_btn")
                    ) {
                        Text("${strings.planReviewerLabel}: $reviewerName")
                        Spacer(Modifier.weight(1f))
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = null)
                    }
                    DropdownMenu(expanded = reviewerMenuOpen, onDismissRequest = { reviewerMenuOpen = false }) {
                        activeEmployees.filter { it.id != ownerId }.forEach { emp ->
                            DropdownMenuItem(
                                text = { Text("${emp.name} (${emp.title})") },
                                onClick = {
                                    reviewerId = emp.id
                                    reviewerMenuOpen = false
                                }
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { onSave(title, description, ownerId, reviewerId, riskLevel, acceptanceCriteria) },
                enabled = validForm,
                modifier = Modifier.testTag("save_task_edit_btn")
            ) {
                Text(strings.saveBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancelBtn)
            }
        }
    )
}

@Composable
fun RejectPlanDialog(
    strings: AppStrings,
    onDismiss: () -> Unit,
    onConfirm: (String) -> Unit
) {
    var reason by remember { mutableStateOf("") }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.planRejectReasonTitle) },
        text = {
            OutlinedTextField(
                value = reason,
                onValueChange = { reason = it },
                label = { Text(strings.planRejectReasonHint) },
                modifier = Modifier.fillMaxWidth().testTag("reject_plan_reason_input"),
                minLines = 2
            )
        },
        confirmButton = {
            Button(
                onClick = { onConfirm(reason) },
                modifier = Modifier.testTag("confirm_reject_plan_btn")
            ) {
                Text(strings.planRejectBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancelBtn) }
        }
    )
}

@Composable
fun NewChangeRequestDialog(
    strings: AppStrings,
    onDismiss: () -> Unit,
    onSubmit: (description: String, impactSummary: String) -> Unit
) {
    var description by remember { mutableStateOf("") }
    var impactSummary by remember { mutableStateOf("") }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.crSubmitTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = description,
                    onValueChange = { description = it },
                    label = { Text(strings.crDescLabel) },
                    modifier = Modifier.fillMaxWidth().testTag("cr_description_input"),
                    minLines = 2
                )
                OutlinedTextField(
                    value = impactSummary,
                    onValueChange = { impactSummary = it },
                    label = { Text(strings.crImpactLabel) },
                    modifier = Modifier.fillMaxWidth().testTag("cr_impact_input"),
                    minLines = 2
                )
            }
        },
        confirmButton = {
            Button(
                onClick = { onSubmit(description, impactSummary) },
                enabled = description.isNotBlank(),
                modifier = Modifier.testTag("submit_cr_dialog_btn")
            ) {
                Text(strings.saveBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancelBtn) }
        }
    )
}
