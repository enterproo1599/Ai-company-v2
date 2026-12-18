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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.RolePromptBuilder
import com.example.domain.models.RoleToolCatalog
import com.example.domain.repository.ProviderWithDetails
import com.example.ui.theme.AppStrings
import java.util.Locale
import kotlin.math.roundToInt

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun EmployeeEditorDialog(
    strings: AppStrings,
    existing: EmployeeEntity?,
    initialDepartmentId: String?,
    departments: List<DepartmentEntity>,
    allEmployees: List<EmployeeEntity>,
    providers: List<ProviderWithDetails>,
    onDismiss: () -> Unit,
    onSave: (
        existing: EmployeeEntity?,
        departmentId: String,
        managerId: String?,
        name: String,
        nameAr: String,
        title: String,
        titleAr: String,
        bio: String,
        experienceYears: Int,
        expertiseList: List<String>,
        personality: String,
        commStyle: String,
        authority: String,
        allowedTools: List<String>,
        providerId: String?,
        modelId: String?,
        fallbackProviderId: String?,
        fallbackModelId: String?,
        temperature: Double,
        rolePrompt: String,
        status: EmployeeStatus
    ) -> Unit
) {
    var name by remember { mutableStateOf(existing?.name ?: "") }
    var nameAr by remember { mutableStateOf(existing?.nameAr ?: "") }
    var title by remember { mutableStateOf(existing?.title ?: "") }
    var titleAr by remember { mutableStateOf(existing?.titleAr ?: "") }
    var departmentId by remember {
        mutableStateOf(existing?.departmentId ?: initialDepartmentId ?: departments.firstOrNull()?.id.orEmpty())
    }
    var managerId by remember { mutableStateOf(existing?.managerId) }
    var status by remember { mutableStateOf(existing?.status ?: EmployeeStatus.ACTIVE) }
    var yearsText by remember { mutableStateOf((existing?.experienceYears ?: 8).toString()) }
    var bio by remember { mutableStateOf(existing?.bio ?: "") }
    var expertiseText by remember {
        mutableStateOf(
            existing?.let { parseStringListJson(it.expertiseJson).joinToString("\n") }
                ?: "Domain analysis\nEvidence citation\nRisk identification\nStructured reporting\nQuality self-verification"
        )
    }
    var personality by remember { mutableStateOf(existing?.personality ?: "Analytical, evidence-driven, and collaborative") }
    var commStyle by remember { mutableStateOf(existing?.commStyle ?: "Concise, structured prose with cited sources.") }
    var authority by remember { mutableStateOf(existing?.authority ?: "Executes assigned tasks and escalates blockers.") }
    var allowedTools by remember {
        mutableStateOf(existing?.let { parseStringListJson(it.allowedToolsJson).toSet() } ?: setOf(RoleToolCatalog.KNOWLEDGE_SEARCH, RoleToolCatalog.WORKSPACE_READ))
    }
    var providerId by remember { mutableStateOf(existing?.providerId) }
    var modelId by remember { mutableStateOf(existing?.modelId ?: "") }
    var fallbackProviderId by remember { mutableStateOf(existing?.fallbackProviderId) }
    var fallbackModelId by remember { mutableStateOf(existing?.fallbackModelId ?: "") }
    var temperature by remember { mutableFloatStateOf((existing?.temperature ?: 0.4).toFloat()) }
    var rolePrompt by remember { mutableStateOf(existing?.rolePrompt ?: "") }

    var deptMenuOpen by remember { mutableStateOf(false) }
    var mgrMenuOpen by remember { mutableStateOf(false) }
    var primaryProvOpen by remember { mutableStateOf(false) }
    var primaryModelOpen by remember { mutableStateOf(false) }
    var fallbackProvOpen by remember { mutableStateOf(false) }
    var fallbackModelOpen by remember { mutableStateOf(false) }

    val selectedDept = departments.firstOrNull { it.id == departmentId }
    val selectedMgr = allEmployees.firstOrNull { it.id == managerId }
    val selectedPrimaryProv = providers.firstOrNull { it.provider.id == providerId }
    val selectedFallbackProv = providers.firstOrNull { it.provider.id == fallbackProviderId }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(if (existing == null) strings.hireBtn else "${strings.editBtn}: ${existing.name}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 520.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text("Name (EN)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_employee_name")
                )
                OutlinedTextField(
                    value = nameAr,
                    onValueChange = { nameAr = it },
                    label = { Text("الاسم (AR)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("Title (EN)") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("editor_employee_title")
                )
                OutlinedTextField(
                    value = titleAr,
                    onValueChange = { titleAr = it },
                    label = { Text("المسمى الوظيفي (AR)") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                // Department + Manager pickers
                Box(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { deptMenuOpen = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Department: ${selectedDept?.name ?: departmentId}")
                    }
                    DropdownMenu(expanded = deptMenuOpen, onDismissRequest = { deptMenuOpen = false }) {
                        departments.forEach { d ->
                            DropdownMenuItem(
                                text = { Text(d.name) },
                                onClick = {
                                    departmentId = d.id
                                    deptMenuOpen = false
                                }
                            )
                        }
                    }
                }

                Box(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { mgrMenuOpen = true },
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text("Manager: ${selectedMgr?.name ?: "The Chairman (Top)"}")
                    }
                    DropdownMenu(expanded = mgrMenuOpen, onDismissRequest = { mgrMenuOpen = false }) {
                        DropdownMenuItem(
                            text = { Text("The Chairman (None)") },
                            onClick = {
                                managerId = null
                                mgrMenuOpen = false
                            }
                        )
                        allEmployees.filter { it.id != existing?.id }.forEach { candidate ->
                            DropdownMenuItem(
                                text = { Text("${candidate.name} (${candidate.title})") },
                                onClick = {
                                    managerId = candidate.id
                                    mgrMenuOpen = false
                                }
                            )
                        }
                    }
                }

                // Status chips
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    EmployeeStatus.entries.forEach { st ->
                        FilterChip(
                            selected = status == st,
                            onClick = { status = st },
                            label = { Text(st.name) }
                        )
                    }
                }

                OutlinedTextField(
                    value = yearsText,
                    onValueChange = { yearsText = it },
                    label = { Text("Experience Years") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = bio,
                    onValueChange = { bio = it },
                    label = { Text("Bio") },
                    minLines = 2,
                    maxLines = 4,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = expertiseText,
                    onValueChange = { expertiseText = it },
                    label = { Text("${strings.expertiseLabel} (1 per line)") },
                    minLines = 3,
                    maxLines = 5,
                    modifier = Modifier.fillMaxWidth()
                )

                OutlinedTextField(
                    value = personality,
                    onValueChange = { personality = it },
                    label = { Text("Personality") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = commStyle,
                    onValueChange = { commStyle = it },
                    label = { Text("Communication Style") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )
                OutlinedTextField(
                    value = authority,
                    onValueChange = { authority = it },
                    label = { Text("Authority") },
                    minLines = 2,
                    modifier = Modifier.fillMaxWidth()
                )

                // Allowed Tools chips
                Text(text = strings.allowedToolsLabel, style = MaterialTheme.typography.labelLarge)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    RoleToolCatalog.allTools.forEach { toolId ->
                        val selected = toolId in allowedTools
                        FilterChip(
                            selected = selected,
                            onClick = {
                                allowedTools = if (selected) allowedTools - toolId else allowedTools + toolId
                            },
                            label = { Text(toolId, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }

                HorizontalDivider()

                // Primary Provider & Model
                Text(text = strings.primaryModelLabel, style = MaterialTheme.typography.labelLarge)
                Box(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { primaryProvOpen = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("editor_primary_provider_btn")
                    ) {
                        Text(selectedPrimaryProv?.provider?.name ?: strings.companyDefaultOption)
                    }
                    DropdownMenu(expanded = primaryProvOpen, onDismissRequest = { primaryProvOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(strings.companyDefaultOption) },
                            onClick = {
                                providerId = null
                                modelId = ""
                                primaryProvOpen = false
                            }
                        )
                        providers.forEach { p ->
                            DropdownMenuItem(
                                text = { Text("${p.provider.name} (${p.provider.type.name})") },
                                onClick = {
                                    providerId = p.provider.id
                                    if (modelId.isBlank()) {
                                        modelId = p.models.firstOrNull()?.entity?.modelId.orEmpty()
                                    }
                                    primaryProvOpen = false
                                }
                            )
                        }
                    }
                }

                if (providerId != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = modelId,
                            onValueChange = { modelId = it },
                            label = { Text("Primary Model ID") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("editor_primary_model_input")
                        )
                        if (!selectedPrimaryProv?.models.isNullOrEmpty()) {
                            Box {
                                OutlinedButton(onClick = { primaryModelOpen = true }) {
                                    Text("Pick")
                                }
                                DropdownMenu(expanded = primaryModelOpen, onDismissRequest = { primaryModelOpen = false }) {
                                    selectedPrimaryProv?.models.orEmpty().forEach { m ->
                                        DropdownMenuItem(
                                            text = { Text(m.entity.modelId) },
                                            onClick = {
                                                modelId = m.entity.modelId
                                                primaryModelOpen = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Fallback Provider & Model
                Text(text = strings.fallbackModelLabel, style = MaterialTheme.typography.labelLarge)
                Box(modifier = Modifier.fillMaxWidth()) {
                    OutlinedButton(
                        onClick = { fallbackProvOpen = true },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("editor_fallback_provider_btn")
                    ) {
                        Text(selectedFallbackProv?.provider?.name ?: strings.noFallbackOption)
                    }
                    DropdownMenu(expanded = fallbackProvOpen, onDismissRequest = { fallbackProvOpen = false }) {
                        DropdownMenuItem(
                            text = { Text(strings.noFallbackOption) },
                            onClick = {
                                fallbackProviderId = null
                                fallbackModelId = ""
                                fallbackProvOpen = false
                            }
                        )
                        providers.forEach { p ->
                            DropdownMenuItem(
                                text = { Text("${p.provider.name} (${p.provider.type.name})") },
                                onClick = {
                                    fallbackProviderId = p.provider.id
                                    if (fallbackModelId.isBlank()) {
                                        fallbackModelId = p.models.firstOrNull()?.entity?.modelId.orEmpty()
                                    }
                                    fallbackProvOpen = false
                                }
                            )
                        }
                    }
                }

                if (fallbackProviderId != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedTextField(
                            value = fallbackModelId,
                            onValueChange = { fallbackModelId = it },
                            label = { Text("Fallback Model ID") },
                            singleLine = true,
                            modifier = Modifier
                                .weight(1f)
                                .testTag("editor_fallback_model_input")
                        )
                        if (!selectedFallbackProv?.models.isNullOrEmpty()) {
                            Box {
                                OutlinedButton(onClick = { fallbackModelOpen = true }) {
                                    Text("Pick")
                                }
                                DropdownMenu(expanded = fallbackModelOpen, onDismissRequest = { fallbackModelOpen = false }) {
                                    selectedFallbackProv?.models.orEmpty().forEach { m ->
                                        DropdownMenuItem(
                                            text = { Text(m.entity.modelId) },
                                            onClick = {
                                                fallbackModelId = m.entity.modelId
                                                fallbackModelOpen = false
                                            }
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                Text(
                    text = "${strings.temperatureLabel}: ${String.format(Locale.US, "%.2f", temperature)}",
                    style = MaterialTheme.typography.labelLarge
                )
                Slider(
                    value = temperature,
                    onValueChange = { temperature = ((it * 20f).roundToInt() / 20f).coerceIn(0f, 1.5f) },
                    valueRange = 0f..1.5f
                )

                HorizontalDivider()

                Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    Text(text = strings.rolePromptLabel, style = MaterialTheme.typography.labelLarge)
                    TextButton(onClick = {
                        val skills = expertiseText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                        rolePrompt = RolePromptBuilder.buildAppendixBPrompt(
                            name = name.ifBlank { "Specialist" },
                            title = title.ifBlank { "Specialist" },
                            departmentName = selectedDept?.name ?: departmentId,
                            managerTitle = selectedMgr?.title ?: "The Chairman",
                            seniority = "Specialist",
                            expertiseWithStandards = skills.ifEmpty { listOf("Evidence-backed domain analysis") },
                            decideAlone = authority.ifBlank { "Task execution within assigned scope" },
                            needsApproval = "Plan changes, external actions, and budget overrides",
                            mustEscalate = "Out-of-scope requests, blockers, or repeated review rework",
                            allowedTools = allowedTools.toList(),
                            boundaries = "Work strictly within ${title.ifBlank { "your" }} role.",
                            commStyle = commStyle
                        )
                    }) {
                        Text(strings.regeneratePromptBtn)
                    }
                }
                OutlinedTextField(
                    value = rolePrompt,
                    onValueChange = { rolePrompt = it },
                    minLines = 4,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank() && title.isNotBlank() && departmentId.isNotBlank(),
                onClick = {
                    val skills = expertiseText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                    onSave(
                        existing,
                        departmentId,
                        managerId,
                        name,
                        nameAr,
                        title,
                        titleAr,
                        bio,
                        yearsText.toIntOrNull() ?: 5,
                        skills,
                        personality,
                        commStyle,
                        authority,
                        allowedTools.toList(),
                        providerId,
                        modelId.ifBlank { null },
                        fallbackProviderId,
                        fallbackModelId.ifBlank { null },
                        temperature.toDouble(),
                        rolePrompt,
                        status
                    )
                    onDismiss()
                },
                modifier = Modifier.testTag("editor_save_employee_btn")
            ) {
                Text(strings.saveBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancelBtn) }
        }
    )
}

@Composable
fun HandbookEditorDialog(
    strings: AppStrings,
    currentHandbook: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    onResetDefault: () -> Unit
) {
    var draft by remember(currentHandbook) { mutableStateOf(currentHandbook) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.handbookTitle) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(
                    value = draft,
                    onValueChange = { draft = it },
                    minLines = 10,
                    maxLines = 18,
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 240.dp, max = 420.dp)
                        .testTag("handbook_editor_input")
                )
                TextButton(
                    onClick = {
                        onResetDefault()
                        onDismiss()
                    }
                ) {
                    Text(strings.handbookResetBtn)
                }
            }
        },
        confirmButton = {
            Button(
                enabled = draft.isNotBlank(),
                onClick = {
                    onSave(draft)
                    onDismiss()
                },
                modifier = Modifier.testTag("handbook_save_btn")
            ) {
                Text(strings.saveBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancelBtn) }
        }
    )
}

@Composable
fun MoveEmployeeDialog(
    strings: AppStrings,
    employee: EmployeeEntity,
    departments: List<DepartmentEntity>,
    onDismiss: () -> Unit,
    onConfirm: (targetDepartmentId: String) -> Unit
) {
    var selectedDeptId by remember { mutableStateOf(employee.departmentId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${strings.moveDeptBtn}: ${employee.name}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                departments.forEach { dept ->
                    FilterChip(
                        selected = selectedDeptId == dept.id,
                        onClick = { selectedDeptId = dept.id },
                        label = { Text("${dept.name} (${dept.nameAr})") },
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = selectedDeptId != employee.departmentId,
                onClick = {
                    onConfirm(selectedDeptId)
                    onDismiss()
                }
            ) {
                Text(strings.saveBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancelBtn) }
        }
    )
}

@Composable
fun MergeDepartmentsDialog(
    strings: AppStrings,
    departments: List<DepartmentEntity>,
    onDismiss: () -> Unit,
    onMerge: (sourceId: String, targetId: String) -> Unit
) {
    var sourceId by remember { mutableStateOf(departments.lastOrNull()?.id.orEmpty()) }
    var targetId by remember { mutableStateOf(departments.firstOrNull()?.id.orEmpty()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.mergeDeptsBtn) },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text("Source Department (will be merged and removed):", style = MaterialTheme.typography.labelLarge)
                departments.forEach { dept ->
                    FilterChip(
                        selected = sourceId == dept.id,
                        onClick = { sourceId = dept.id },
                        label = { Text(dept.name) }
                    )
                }
                Spacer(modifier = Modifier.height(6.dp))
                Text("Target Department (keeps all members):", style = MaterialTheme.typography.labelLarge)
                departments.forEach { dept ->
                    FilterChip(
                        selected = targetId == dept.id,
                        onClick = { targetId = dept.id },
                        label = { Text(dept.name) }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = sourceId.isNotBlank() && targetId.isNotBlank() && sourceId != targetId,
                onClick = {
                    onMerge(sourceId, targetId)
                    onDismiss()
                }
            ) {
                Text(strings.mergeDeptsBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancelBtn) }
        }
    )
}

@Composable
fun DepartmentEditorDialog(
    strings: AppStrings,
    department: DepartmentEntity,
    specialistsInDept: List<EmployeeEntity>,
    onDismiss: () -> Unit,
    onSave: (DepartmentEntity) -> Unit
) {
    var name by remember { mutableStateOf(department.name) }
    var nameAr by remember { mutableStateOf(department.nameAr) }
    var charter by remember { mutableStateOf(department.charter) }
    var kpis by remember { mutableStateOf(department.kpis) }
    var headId by remember { mutableStateOf(department.headEmployeeId) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${strings.editBtn}: ${department.name}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(value = name, onValueChange = { name = it }, label = { Text("Name (EN)") }, singleLine = true)
                OutlinedTextField(value = nameAr, onValueChange = { nameAr = it }, label = { Text("الاسم (AR)") }, singleLine = true)
                OutlinedTextField(value = charter, onValueChange = { charter = it }, label = { Text(strings.charterLabel) }, minLines = 3)
                OutlinedTextField(value = kpis, onValueChange = { kpis = it }, label = { Text(strings.kpisLabel) }, minLines = 2)
                Text(strings.headLabel, style = MaterialTheme.typography.labelLarge)
                specialistsInDept.forEach { emp ->
                    FilterChip(
                        selected = headId == emp.id,
                        onClick = { headId = emp.id },
                        label = { Text("${emp.name} (${emp.status.name})") }
                    )
                }
            }
        },
        confirmButton = {
            Button(
                enabled = name.isNotBlank(),
                onClick = {
                    onSave(
                        department.copy(
                            name = name.trim(),
                            nameAr = nameAr.trim().ifBlank { name.trim() },
                            charter = charter.trim(),
                            kpis = kpis.trim(),
                            headEmployeeId = headId
                        )
                    )
                    onDismiss()
                }
            ) {
                Text(strings.saveBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancelBtn) }
        }
    )
}
