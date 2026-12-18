package com.example.ui.screens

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
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ArrowDownward
import androidx.compose.material.icons.outlined.ArrowUpward
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.ViewKanban
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ScrollableTabRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.TaskEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.ProjectStatus
import com.example.domain.models.RiskLevel
import com.example.domain.models.TaskStatus
import com.example.ui.components.ScreenUiState
import com.example.ui.components.StateScaffold
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.flow.Flow
import java.util.Locale

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ProjectsTabScreen(
    strings: AppStrings,
    language: AppLanguage,
    state: ScreenUiState<PlanReviewContentData>,
    events: Flow<String>,
    onRetry: () -> Unit,
    onSelectProject: (String) -> Unit = {},
    onGeneratePlan: (String) -> Unit,
    onLockPlan: (String) -> Unit,
    onRejectPlan: (String, String) -> Unit = { _, _ -> },
    onToggleAutoApprove: (Boolean) -> Unit = {},
    onUpdateTask: (String, String, String, String, String, String, RiskLevel, String) -> Unit = { _, _, _, _, _, _, _, _ -> },
    onReorderTask: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onSubmitChangeRequest: (String, String, String) -> Unit = { _, _, _ -> },
    onDecideChangeRequest: (String, Boolean) -> Unit = { _, _ -> },
    onStartExecution: (String) -> Unit = {},
    onPauseExecution: (String) -> Unit = {},
    onResumeExecution: (String) -> Unit = {},
    onStopExecution: (String) -> Unit = {},
    onUnblockTask: (String, String) -> Unit = { _, _ -> },
    onOpenTaskResult: (String, String) -> Unit = { _, _ -> },
    onOpenDelivery: (String) -> Unit = {},
    onRunFinalQa: (String) -> Unit = {},
    onApproveBudget: (String, String) -> Unit = { _, _ -> }
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(events) {
        events.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    var selectedSubTab by remember { mutableIntStateOf(0) }
    var editingTask by remember { mutableStateOf<TaskEntity?>(null) }
    var showRejectDialog by remember { mutableStateOf(false) }
    var showNewCrDialog by remember { mutableStateOf(false) }

    StateScaffold(
        state = state,
        emptyIcon = Icons.Outlined.ViewKanban,
        loadingLabel = strings.loadingLabel,
        errorTitle = strings.errorDefaultTitle,
        retryLabel = strings.retryLabel,
        onRetry = onRetry,
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_projects")
    ) { data ->
        val semantic = LocalSemanticColors.current
        val proj = data.project
        val plan = data.plan
        val employeesById = remember(data.activeEmployees) {
            data.activeEmployees.associateBy { it.id }
        }
        val depsByTask = remember(data.dependencies) {
            data.dependencies.groupBy { it.taskId }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(16.dp)
                    .testTag("projects_lazy_list"),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Project Switcher & Status Header
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        if (data.projects.size > 1) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .horizontalScroll(rememberScrollState()),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                data.projects.forEach { item ->
                                    FilterChip(
                                        selected = item.id == proj.id,
                                        onClick = { onSelectProject(item.id) },
                                        label = { Text(item.title) },
                                        modifier = Modifier.testTag("projects_chip_${item.id}")
                                    )
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = proj.title,
                                style = MaterialTheme.typography.titleLarge,
                                modifier = Modifier.weight(1f)
                            )
                            Surface(
                                color = when {
                                    proj.status == ProjectStatus.FAILED || proj.status == ProjectStatus.FAILED_WITH_REPORT -> semantic.danger
                                    proj.planLocked -> semantic.healthy
                                    else -> semantic.warning
                                },
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(
                                    text = if (proj.planLocked && proj.status == ProjectStatus.EXECUTING) strings.planLockedBadge else proj.status.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }

                        Text(
                            text = proj.request,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )

                        // Auto-Approve Toggle
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = strings.planAutoApproveLabel,
                                style = MaterialTheme.typography.bodyMedium
                            )
                            Switch(
                                checked = data.autoApprovePlans,
                                onCheckedChange = onToggleAutoApprove,
                                modifier = Modifier.testTag("auto_approve_switch")
                            )
                        }
                    }
                }

                // Sub-Tabs: Plan | Kanban | Dependencies | Change Requests | Timeline
                item {
                    val subTabs = listOf(
                        strings.planTabPlan,
                        strings.planTabKanban,
                        strings.planTabDependencies,
                        strings.planTabChangeRequests,
                        strings.planTabTimeline
                    )
                    ScrollableTabRow(selectedTabIndex = selectedSubTab, edgePadding = 8.dp) {
                        subTabs.forEachIndexed { idx, label ->
                            Tab(
                                selected = selectedSubTab == idx,
                                onClick = { selectedSubTab = idx },
                                text = { Text(label, maxLines = 1) },
                                modifier = Modifier.testTag("projects_subtab_$idx")
                            )
                        }
                    }
                }

                when (selectedSubTab) {
                    0 -> {
                        item {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                if (plan == null) {
                                    Button(
                                        onClick = { onGeneratePlan(proj.id) },
                                        enabled = !data.isPlanning,
                                        modifier = Modifier.testTag("generate_plan_btn")
                                    ) {
                                        if (data.isPlanning) {
                                            CircularProgressIndicator(
                                                modifier = Modifier.size(18.dp),
                                                color = MaterialTheme.colorScheme.onPrimary
                                            )
                                        } else {
                                            Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(strings.planGenerateBtn)
                                        }
                                    }
                                } else if (!proj.planLocked) {
                                    Button(
                                        onClick = { onLockPlan(proj.id) },
                                        enabled = !data.isPlanning,
                                        modifier = Modifier.testTag("lock_plan_btn")
                                    ) {
                                        Icon(Icons.Outlined.Lock, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(strings.planLockBtn)
                                    }
                                    OutlinedButton(
                                        onClick = { showRejectDialog = true },
                                        enabled = !data.isPlanning,
                                        colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.danger),
                                        modifier = Modifier.testTag("reject_plan_btn")
                                    ) {
                                        Icon(Icons.Outlined.Close, null, Modifier.size(18.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text(strings.planRejectBtn)
                                    }
                                    OutlinedButton(
                                        onClick = { onGeneratePlan(proj.id) },
                                        enabled = !data.isPlanning,
                                        modifier = Modifier.testTag("regenerate_plan_btn")
                                    ) {
                                        Text(strings.planRegenerateBtn)
                                    }
                                } else {
                                    // Post-lock Phase 4A Execution Controls
                                    if (proj.status == ProjectStatus.EXECUTING) {
                                        Button(
                                            onClick = { onStartExecution(proj.id) },
                                            modifier = Modifier.testTag("execute_project_btn")
                                        ) {
                                            Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(strings.execRunBtn)
                                        }
                                        OutlinedButton(
                                            onClick = { onPauseExecution(proj.id) },
                                            modifier = Modifier.testTag("pause_project_btn")
                                        ) {
                                            Icon(Icons.Outlined.Pause, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(strings.execPauseBtn)
                                        }
                                    } else if (proj.status == ProjectStatus.PAUSED) {
                                        Button(
                                            onClick = { onResumeExecution(proj.id) },
                                            modifier = Modifier.testTag("resume_project_btn")
                                        ) {
                                            Icon(Icons.Outlined.PlayArrow, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(strings.execResumeBtn)
                                        }
                                    }
                                    if (proj.status == ProjectStatus.EXECUTING || proj.status == ProjectStatus.PAUSED) {
                                        OutlinedButton(
                                            onClick = { onStopExecution(proj.id) },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.danger),
                                            modifier = Modifier.testTag("stop_project_btn")
                                        ) {
                                            Icon(Icons.Outlined.Stop, null, Modifier.size(18.dp))
                                            Spacer(Modifier.width(6.dp))
                                            Text(strings.execStopBtn)
                                        }
                                    }
                                    val allTasksDone = data.tasks.isNotEmpty() && data.tasks.all { it.status == TaskStatus.Done }
                                    if (proj.status == ProjectStatus.EXECUTING && allTasksDone) {
                                        Button(
                                            onClick = { onRunFinalQa(proj.id) },
                                            modifier = Modifier.testTag("run_final_qa_btn")
                                        ) {
                                            Text(strings.runFinalQaBtn)
                                        }
                                    }
                                    if (proj.status == ProjectStatus.FINAL_REVIEW ||
                                        proj.status == ProjectStatus.AWAITING_SIGNOFF ||
                                        proj.status == ProjectStatus.DELIVERED ||
                                        proj.status == ProjectStatus.ARCHIVED ||
                                        proj.status == ProjectStatus.FAILED_WITH_REPORT
                                    ) {
                                        Button(
                                            onClick = { onOpenDelivery(proj.id) },
                                            modifier = Modifier.testTag("open_delivery_btn")
                                        ) {
                                            Text(strings.openDeliveryBtn)
                                        }
                                    }
                                }
                            }
                        }

                        val pendingBudgetApproval = data.approvals.firstOrNull {
                            it.kind == com.example.domain.models.ApprovalKind.BUDGET &&
                                it.status == com.example.domain.models.ApprovalStatus.PENDING
                        }
                        if (pendingBudgetApproval != null) {
                            item {
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = semantic.warning.copy(alpha = 0.14f)),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("pending_budget_approval_card")
                                ) {
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(12.dp),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = pendingBudgetApproval.note ?: strings.planBudgetOverrunWarning,
                                            style = MaterialTheme.typography.bodySmall,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Spacer(Modifier.width(8.dp))
                                        Button(
                                            onClick = { onApproveBudget(proj.id, pendingBudgetApproval.id) },
                                            modifier = Modifier.testTag("approve_budget_btn")
                                        ) {
                                            Text(strings.crApproveBtn)
                                        }
                                    }
                                }
                            }
                        }

                        if (plan != null) {
                            item {
                                val overrun = plan.totalEstimatedCostUsd > proj.budgetCapUsd + 1e-6
                                Card(
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("plan_cost_summary_card")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Text(text = strings.planSummaryTitle, style = MaterialTheme.typography.titleMedium)
                                        Text(text = plan.summary, style = MaterialTheme.typography.bodyMedium)
                                        val estFormatted = String.format(Locale.US, "%.2f", plan.totalEstimatedCostUsd)
                                        val capFormatted = String.format(Locale.US, "%.2f", proj.budgetCapUsd)
                                        Text(
                                            text = "${strings.planCostEstimateLabel}: \$$estFormatted / ${strings.planBudgetCapLabel}: \$$capFormatted",
                                            style = MaterialTheme.typography.labelMedium,
                                            color = if (overrun) semantic.danger else semantic.healthy
                                        )
                                        if (overrun || !plan.budgetWarning.isNullOrBlank()) {
                                            Row(verticalAlignment = Alignment.CenterVertically) {
                                                Icon(
                                                    Icons.Outlined.WarningAmber,
                                                    contentDescription = null,
                                                    tint = semantic.warning,
                                                    modifier = Modifier.size(16.dp)
                                                )
                                                Spacer(Modifier.width(6.dp))
                                                Text(
                                                    text = plan.budgetWarning ?: strings.planBudgetOverrunWarning,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = semantic.warning
                                                )
                                            }
                                        }
                                    }
                                }
                            }

                            itemsIndexed(data.tasks, key = { _, t -> t.id }) { index, task ->
                                val ownerName = task.ownerId?.let { employeesById[it]?.name ?: it } ?: "—"
                                val reviewerName = task.reviewerId?.let { employeesById[it]?.name ?: it } ?: "—"
                                val taskDeps = depsByTask[task.id].orEmpty()

                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f)
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("task_card_${task.id}")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Text(
                                                text = "${index + 1}. ${task.title}",
                                                style = MaterialTheme.typography.titleSmall,
                                                modifier = Modifier.weight(1f)
                                            )
                                            Surface(
                                                color = MaterialTheme.colorScheme.primaryContainer,
                                                shape = MaterialTheme.shapes.small
                                            ) {
                                                Text(
                                                    text = task.status.name,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                        Text(
                                            text = task.description,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                        Text(
                                            text = "${strings.planOwnerLabel}: $ownerName • ${strings.planReviewerLabel}: $reviewerName • ${strings.planRiskLabel}: ${task.riskLevel.name}",
                                            style = MaterialTheme.typography.labelSmall
                                        )
                                        if (taskDeps.isNotEmpty()) {
                                            Text(
                                                text = "${strings.planDepsDependsOnLabel}: ${taskDeps.joinToString(", ") { it.dependsOnTaskId }}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.primary
                                            )
                                        }
                                        Text(
                                            text = "${strings.planCriteriaLabel}: ${task.acceptanceCriteria}",
                                            style = MaterialTheme.typography.labelSmall
                                        )

                                        if (!task.blockedReason.isNullOrBlank()) {
                                            Text(
                                                text = "${strings.taskBlockedLabel}: ${task.blockedReason}",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = semantic.danger
                                            )
                                        }
                                        if (task.status == TaskStatus.Blocked) {
                                            OutlinedButton(
                                                onClick = { onUnblockTask(proj.id, task.id) },
                                                modifier = Modifier.testTag("unblock_plan_task_${task.id}")
                                            ) {
                                                Text(strings.taskUnblockRetryBtn)
                                            }
                                        }

                                        if (proj.planLocked || !task.resultJson.isNullOrBlank() || !task.toolTraceJson.isNullOrBlank()) {
                                            OutlinedButton(
                                                onClick = { onOpenTaskResult(proj.id, task.id) },
                                                modifier = Modifier.testTag("open_task_result_${task.id}")
                                            ) {
                                                Text(strings.viewResultBtn)
                                            }
                                        }

                                        if (!proj.planLocked) {
                                            Row(
                                                modifier = Modifier.fillMaxWidth(),
                                                horizontalArrangement = Arrangement.End
                                            ) {
                                                IconButton(
                                                    onClick = { onReorderTask(proj.id, task.id, true) },
                                                    enabled = index > 0,
                                                    modifier = Modifier.testTag("move_up_${task.id}")
                                                ) {
                                                    Icon(Icons.Outlined.ArrowUpward, contentDescription = "Move Up")
                                                }
                                                IconButton(
                                                    onClick = { onReorderTask(proj.id, task.id, false) },
                                                    enabled = index < data.tasks.lastIndex,
                                                    modifier = Modifier.testTag("move_down_${task.id}")
                                                ) {
                                                    Icon(Icons.Outlined.ArrowDownward, contentDescription = "Move Down")
                                                }
                                                IconButton(
                                                    onClick = { editingTask = task },
                                                    modifier = Modifier.testTag("edit_task_${task.id}")
                                                ) {
                                                    Icon(Icons.Outlined.Edit, contentDescription = strings.editBtn)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }

                    1 -> {
                        item {
                            KanbanBoardSection(
                                strings = strings,
                                tasks = data.tasks,
                                dependencies = data.dependencies,
                                employeesById = employeesById,
                                onUnblockTask = { taskId -> onUnblockTask(proj.id, taskId) },
                                onOpenTaskResult = { taskId -> onOpenTaskResult(proj.id, taskId) }
                            )
                        }
                    }

                    2 -> {
                        item {
                            DependencyDagSection(
                                strings = strings,
                                tasks = data.tasks,
                                dependencies = data.dependencies
                            )
                        }
                    }

                    3 -> {
                        item {
                            ChangeRequestsSection(
                                strings = strings,
                                planLocked = proj.planLocked,
                                changeRequests = data.changeRequests,
                                approvals = data.approvals,
                                onOpenNewChangeRequest = { showNewCrDialog = true },
                                onDecideChangeRequest = onDecideChangeRequest
                            )
                        }
                    }

                    4 -> {
                        item {
                            TimelineSection(
                                strings = strings,
                                project = proj,
                                tasks = data.tasks,
                                dependencies = data.dependencies,
                                employeesById = employeesById
                            )
                        }
                    }
                }

                item { Spacer(modifier = Modifier.height(20.dp)) }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        val currentEditing = editingTask
        if (currentEditing != null) {
            TaskEditDialog(
                strings = strings,
                task = currentEditing,
                activeEmployees = data.activeEmployees,
                onDismiss = { editingTask = null },
                onSave = { title, desc, ownerId, reviewerId, risk, criteria ->
                    onUpdateTask(proj.id, currentEditing.id, title, desc, ownerId, reviewerId, risk, criteria)
                    editingTask = null
                }
            )
        }

        if (showRejectDialog) {
            RejectPlanDialog(
                strings = strings,
                onDismiss = { showRejectDialog = false },
                onConfirm = { reason ->
                    onRejectPlan(proj.id, reason)
                    showRejectDialog = false
                }
            )
        }

        if (showNewCrDialog) {
            NewChangeRequestDialog(
                strings = strings,
                onDismiss = { showNewCrDialog = false },
                onSubmit = { desc, impact ->
                    onSubmitChangeRequest(proj.id, desc, impact)
                    showNewCrDialog = false
                }
            )
        }
    }
}
