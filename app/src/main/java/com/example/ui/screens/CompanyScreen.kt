package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountTree
import androidx.compose.material.icons.outlined.Apartment
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.MergeType
import androidx.compose.material.icons.outlined.PersonAdd
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.EmployeeStatus
import com.example.ui.components.ScreenUiState
import com.example.ui.components.StateScaffold
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.flow.Flow

private enum class CompanyViewMode { DEPARTMENTS, ORG_CHART }

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun CompanyScreen(
    strings: AppStrings,
    language: AppLanguage,
    state: ScreenUiState<CompanyContentData>,
    events: Flow<String>,
    onRetry: () -> Unit,
    onOpenDepartment: (String) -> Unit,
    onOpenEmployee: (String) -> Unit,
    onOpenDm: (String) -> Unit,
    onSaveEmployee: (
        EmployeeEntity?, String, String?, String, String, String, String, String,
        Int, List<String>, String, String, String, List<String>,
        String?, String?, String?, String?, Double, String, EmployeeStatus
    ) -> Unit,
    onMergeDepartments: (String, String) -> Unit,
    onSaveHandbook: (String) -> Unit,
    onResetHandbook: () -> Unit
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(events) {
        events.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    var viewMode by remember { mutableStateOf(CompanyViewMode.DEPARTMENTS) }
    var statusFilter by remember { mutableStateOf<EmployeeStatus?>(null) }
    var showHireDialog by remember { mutableStateOf(false) }
    var showMergeDialog by remember { mutableStateOf(false) }
    var showHandbookDialog by remember { mutableStateOf(false) }

    StateScaffold(
        state = state,
        emptyIcon = Icons.Outlined.Apartment,
        loadingLabel = strings.loadingLabel,
        errorTitle = strings.errorDefaultTitle,
        retryLabel = strings.retryLabel,
        onRetry = onRetry,
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_company")
    ) { data ->
        val semantic = LocalSemanticColors.current
        val filteredEmployees = remember(data.employees, statusFilter) {
            if (statusFilter == null) data.employees else data.employees.filter { it.status == statusFilter }
        }

        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(horizontal = 16.dp)
                    .testTag("company_list"),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Spacer(modifier = Modifier.height(12.dp))
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .widthIn(max = 720.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(text = strings.companyTitle, style = MaterialTheme.typography.headlineSmall)

                        // Metrics summary bar
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            MetricBadge(label = strings.departmentsTab, value = "${data.departments.size}", color = MaterialTheme.colorScheme.primary)
                            MetricBadge(label = strings.filterActive, value = "${data.activeCount}", color = semantic.healthy)
                            MetricBadge(label = strings.filterDormant, value = "${data.dormantCount}", color = semantic.warning)
                            if (data.firedCount > 0) {
                                MetricBadge(label = strings.filterFired, value = "${data.firedCount}", color = semantic.danger)
                            }
                        }

                        // Action toolbar
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { showHireDialog = true },
                                modifier = Modifier.testTag("hire_specialist_btn")
                            ) {
                                Icon(Icons.Outlined.PersonAdd, null, Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(strings.hireBtn)
                            }
                            OutlinedButton(
                                onClick = { showHandbookDialog = true },
                                modifier = Modifier.testTag("open_handbook_btn")
                            ) {
                                Icon(Icons.Outlined.MenuBook, null, Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(strings.handbookBtn)
                            }
                            if (data.departments.size >= 2) {
                                OutlinedButton(
                                    onClick = { showMergeDialog = true },
                                    modifier = Modifier.testTag("merge_depts_btn")
                                ) {
                                    Icon(Icons.Outlined.MergeType, null, Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(strings.mergeDeptsBtn)
                                }
                            }
                        }

                        // View switch: Departments vs Org Chart
                        SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                            SegmentedButton(
                                selected = viewMode == CompanyViewMode.DEPARTMENTS,
                                onClick = { viewMode = CompanyViewMode.DEPARTMENTS },
                                shape = SegmentedButtonDefaults.itemShape(0, 2),
                                icon = { Icon(Icons.Outlined.Apartment, null, Modifier.size(18.dp)) },
                                modifier = Modifier.testTag("mode_departments_btn")
                            ) {
                                Text(strings.departmentsTab)
                            }
                            SegmentedButton(
                                selected = viewMode == CompanyViewMode.ORG_CHART,
                                onClick = { viewMode = CompanyViewMode.ORG_CHART },
                                shape = SegmentedButtonDefaults.itemShape(1, 2),
                                icon = { Icon(Icons.Outlined.AccountTree, null, Modifier.size(18.dp)) },
                                modifier = Modifier.testTag("mode_orgchart_btn")
                            ) {
                                Text(strings.orgChartTab)
                            }
                        }

                        // Status filter chips
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(
                                selected = statusFilter == null,
                                onClick = { statusFilter = null },
                                label = { Text("${strings.filterAll} (${data.employees.size})") },
                                modifier = Modifier.testTag("filter_all")
                            )
                            FilterChip(
                                selected = statusFilter == EmployeeStatus.ACTIVE,
                                onClick = { statusFilter = EmployeeStatus.ACTIVE },
                                label = { Text("${strings.filterActive} (${data.activeCount})") },
                                modifier = Modifier.testTag("filter_active")
                            )
                            FilterChip(
                                selected = statusFilter == EmployeeStatus.DORMANT,
                                onClick = { statusFilter = EmployeeStatus.DORMANT },
                                label = { Text("${strings.filterDormant} (${data.dormantCount})") },
                                modifier = Modifier.testTag("filter_dormant")
                            )
                            if (data.firedCount > 0) {
                                FilterChip(
                                    selected = statusFilter == EmployeeStatus.FIRED,
                                    onClick = { statusFilter = EmployeeStatus.FIRED },
                                    label = { Text("${strings.filterFired} (${data.firedCount})") }
                                )
                            }
                        }
                    }
                }

                if (viewMode == CompanyViewMode.DEPARTMENTS) {
                    items(data.departments, key = { it.id }) { dept ->
                        val deptEmployees = filteredEmployees.filter { it.departmentId == dept.id }
                        if (statusFilter == null || deptEmployees.isNotEmpty()) {
                            DepartmentSummaryCard(
                                department = dept,
                                language = language,
                                specialists = deptEmployees,
                                strings = strings,
                                onOpenDepartment = { onOpenDepartment(dept.id) },
                                onOpenEmployee = onOpenEmployee,
                                onOpenDm = onOpenDm
                            )
                        }
                    }
                } else {
                    val roots = filteredEmployees.filter { emp ->
                        emp.managerId == null || filteredEmployees.none { it.id == emp.managerId }
                    }
                    items(roots, key = { "org_${it.id}" }) { rootEmp ->
                        OrgTreeNode(
                            employee = rootEmp,
                            allEmployees = filteredEmployees,
                            departments = data.departments,
                            language = language,
                            depth = 0,
                            visited = setOf(rootEmp.id),
                            strings = strings,
                            onOpenEmployee = onOpenEmployee,
                            onOpenDm = onOpenDm
                        )
                    }
                }

                item { Spacer(modifier = Modifier.height(20.dp)) }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        if (showHireDialog) {
            EmployeeEditorDialog(
                strings = strings,
                existing = null,
                initialDepartmentId = data.departments.firstOrNull()?.id,
                departments = data.departments,
                allEmployees = data.employees,
                providers = data.llmProviders,
                onDismiss = { showHireDialog = false },
                onSave = onSaveEmployee
            )
        }

        if (showMergeDialog) {
            MergeDepartmentsDialog(
                strings = strings,
                departments = data.departments,
                onDismiss = { showMergeDialog = false },
                onMerge = onMergeDepartments
            )
        }

        if (showHandbookDialog) {
            HandbookEditorDialog(
                strings = strings,
                currentHandbook = data.handbook,
                onDismiss = { showHandbookDialog = false },
                onSave = onSaveHandbook,
                onResetDefault = onResetHandbook
            )
        }
    }
}

@Composable
private fun MetricBadge(label: String, value: String, color: androidx.compose.ui.graphics.Color) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = MaterialTheme.shapes.small
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Text(text = value, style = MaterialTheme.typography.titleSmall, color = color)
            Text(text = label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

@Composable
private fun DepartmentSummaryCard(
    department: DepartmentEntity,
    language: AppLanguage,
    specialists: List<EmployeeEntity>,
    strings: AppStrings,
    onOpenDepartment: () -> Unit,
    onOpenEmployee: (String) -> Unit,
    onOpenDm: (String) -> Unit
) {
    val deptTitle = if (language == AppLanguage.AR) department.nameAr else department.name
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenDepartment)
            .testTag("dept_card_${department.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(text = deptTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = department.charter,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = "${specialists.size}",
                        style = MaterialTheme.typography.labelMedium,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            specialists.forEach { emp ->
                SpecialistCompactRow(
                    employee = emp,
                    language = language,
                    strings = strings,
                    onClick = { onOpenEmployee(emp.id) },
                    onDmClick = { onOpenDm(emp.id) }
                )
            }
        }
    }
}

@Composable
fun SpecialistCompactRow(
    employee: EmployeeEntity,
    language: AppLanguage,
    strings: AppStrings,
    onClick: () -> Unit,
    onDmClick: () -> Unit
) {
    val displayName = if (language == AppLanguage.AR) employee.nameAr else employee.name
    val displayTitle = if (language == AppLanguage.AR) employee.titleAr else employee.title

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        shape = MaterialTheme.shapes.small,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .testTag("employee_row_${employee.id}")
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SpecialistAvatar(
                name = employee.name,
                avatarSeed = employee.avatarSeed,
                status = employee.status,
                size = 38.dp
            )
            Spacer(modifier = Modifier.width(10.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.titleSmall,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = displayTitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (!employee.modelId.isNullOrBlank()) {
                    Text(
                        text = "Model: ${employee.modelId}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            EmployeeStatusBadge(status = employee.status)
            IconButton(
                onClick = onDmClick,
                modifier = Modifier.testTag("dm_quick_${employee.id}")
            ) {
                Icon(
                    imageVector = Icons.Outlined.Chat,
                    contentDescription = strings.dmChatBtn,
                    tint = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}

@Composable
private fun OrgTreeNode(
    employee: EmployeeEntity,
    allEmployees: List<EmployeeEntity>,
    departments: List<DepartmentEntity>,
    language: AppLanguage,
    depth: Int,
    visited: Set<String>,
    strings: AppStrings,
    onOpenEmployee: (String) -> Unit,
    onOpenDm: (String) -> Unit
) {
    val deptName = departments.firstOrNull { it.id == employee.departmentId }?.let {
        if (language == AppLanguage.AR) it.nameAr else it.name
    }.orEmpty()
    val children = allEmployees.filter { it.managerId == employee.id && it.id !in visited }

    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = (depth * 18).dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            if (depth > 0) {
                Box(
                    modifier = Modifier
                        .width(2.dp)
                        .height(40.dp)
                        .background(MaterialTheme.colorScheme.outlineVariant)
                )
                Spacer(modifier = Modifier.width(8.dp))
            }
            Column(modifier = Modifier.weight(1f)) {
                if (deptName.isNotEmpty()) {
                    Text(
                        text = deptName,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
                SpecialistCompactRow(
                    employee = employee,
                    language = language,
                    strings = strings,
                    onClick = { onOpenEmployee(employee.id) },
                    onDmClick = { onOpenDm(employee.id) }
                )
            }
        }
        Spacer(modifier = Modifier.height(6.dp))
        children.forEach { child ->
            OrgTreeNode(
                employee = child,
                allEmployees = allEmployees,
                departments = departments,
                language = language,
                depth = (depth + 1).coerceAtMost(4),
                visited = visited + child.id,
                strings = strings,
                onOpenEmployee = onOpenEmployee,
                onOpenDm = onOpenDm
            )
        }
    }
}
