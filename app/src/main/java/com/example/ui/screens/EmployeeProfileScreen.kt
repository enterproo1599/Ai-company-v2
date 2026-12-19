package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.DriveFileMove
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.PersonOff
import androidx.compose.material.icons.outlined.PowerSettingsNew
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.EmployeeStatus
import com.example.ui.components.ScreenUiState
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun EmployeeProfileScreen(
    employeeId: String,
    strings: AppStrings,
    language: AppLanguage,
    companyState: ScreenUiState<CompanyContentData>,
    memories: List<EmployeeMemoryEntity>,
    onBack: () -> Unit,
    onOpenDm: (String) -> Unit,
    onSetStatus: (String, EmployeeStatus) -> Unit,
    onMoveEmployee: (String, String, String?) -> Unit,
    onSaveEmployee: (
        EmployeeEntity?, String, String?, String, String, String, String, String,
        Int, List<String>, String, String, String, List<String>,
        String?, String?, String?, String?, Double, String, EmployeeStatus
    ) -> Unit,
    onToggleHermesTrusted: (String, Boolean) -> Unit = { _, _ -> }
) {
    BackHandler(onBack = onBack)

    val data = (companyState as? ScreenUiState.Content)?.data
    val employee = data?.employees?.firstOrNull { it.id == employeeId }
    val semantic = LocalSemanticColors.current

    var showEditor by remember { mutableStateOf(false) }
    var showMoveDialog by remember { mutableStateOf(false) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_employee_profile")
    ) {
        TopAppBar(
            title = {
                Text(
                    text = employee?.let { if (language == AppLanguage.AR) it.nameAr else it.name }
                        ?: strings.companyTitle
                )
            },
            navigationIcon = {
                IconButton(onClick = onBack, modifier = Modifier.testTag("profile_back_btn")) {
                    Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = strings.closeBtn)
                }
            },
            actions = {
                if (employee != null) {
                    IconButton(
                        onClick = { showEditor = true },
                        modifier = Modifier.testTag("edit_employee_btn")
                    ) {
                        Icon(Icons.Outlined.Edit, contentDescription = strings.editBtn)
                    }
                }
            }
        )

        if (employee == null || data == null) {
            Column(modifier = Modifier.padding(20.dp)) {
                Text(text = strings.loadingLabel, style = MaterialTheme.typography.bodyMedium)
            }
        } else {
            val dept = data.departments.firstOrNull { it.id == employee.departmentId }
            val manager = data.employees.firstOrNull { it.id == employee.managerId }
            val expertise = remember(employee.expertiseJson) { parseStringListJson(employee.expertiseJson) }
            val tools = remember(employee.allowedToolsJson) { parseStringListJson(employee.allowedToolsJson) }

            val primaryProviderName = employee.providerId?.let { pid ->
                data.llmProviders.firstOrNull { it.provider.id == pid }?.provider?.name
            }
            val fallbackProviderName = employee.fallbackProviderId?.let { pid ->
                data.llmProviders.firstOrNull { it.provider.id == pid }?.provider?.name
            }

            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                // Hero card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            SpecialistAvatar(
                                name = employee.name,
                                avatarSeed = employee.avatarSeed,
                                status = employee.status,
                                size = 56.dp
                            )
                            Spacer(modifier = Modifier.width(14.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (language == AppLanguage.AR) employee.nameAr else employee.name,
                                    style = MaterialTheme.typography.titleLarge
                                )
                                Text(
                                    text = if (language == AppLanguage.AR) employee.titleAr else employee.title,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(
                                    text = "${dept?.let { if (language == AppLanguage.AR) it.nameAr else it.name } ?: employee.departmentId} • ${employee.experienceYears}y exp",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            EmployeeStatusBadge(status = employee.status)
                        }

                        Text(text = employee.bio, style = MaterialTheme.typography.bodyMedium)

                        if (manager != null) {
                            Text(
                                text = "Reports to: ${if (language == AppLanguage.AR) manager.nameAr else manager.name}",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Button(
                                onClick = { onOpenDm(employee.id) },
                                modifier = Modifier.testTag("profile_dm_btn")
                            ) {
                                Icon(Icons.Outlined.Chat, null, Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(strings.dmChatBtn)
                            }
                            OutlinedButton(
                                onClick = { showEditor = true },
                                modifier = Modifier.testTag("profile_edit_btn")
                            ) {
                                Icon(Icons.Outlined.Edit, null, Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(strings.editBtn)
                            }
                            if (employee.status == EmployeeStatus.ACTIVE) {
                                OutlinedButton(onClick = { onSetStatus(employee.id, EmployeeStatus.DORMANT) }) {
                                    Icon(Icons.Outlined.PowerSettingsNew, null, Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(strings.setDormantBtn)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { onSetStatus(employee.id, EmployeeStatus.ACTIVE) },
                                    modifier = Modifier.testTag("profile_activate_btn")
                                ) {
                                    Icon(Icons.Outlined.PowerSettingsNew, null, Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(if (employee.status == EmployeeStatus.FIRED) strings.restoreBtn else strings.activateBtn)
                                }
                            }
                            OutlinedButton(onClick = { showMoveDialog = true }) {
                                Icon(Icons.Outlined.DriveFileMove, null, Modifier.size(18.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(strings.moveDeptBtn)
                            }
                            if (employee.status != EmployeeStatus.FIRED) {
                                OutlinedButton(
                                    onClick = { onSetStatus(employee.id, EmployeeStatus.FIRED) },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.danger)
                                ) {
                                    Icon(Icons.Outlined.PersonOff, null, Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(strings.fireBtn)
                                }
                            }
                        }
                    }
                }

                // Workload & Performance Card
                val stats = data.workloadStatsByEmployee[employee.id] ?: EmployeeWorkloadStats()
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("employee_workload_card")
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = strings.workloadPerfTitle, style = MaterialTheme.typography.titleSmall)
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                Text(text = "${stats.activeTasks}", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                                Text(text = strings.workloadActiveTasksLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                Text(text = "${stats.completedTasks}", style = MaterialTheme.typography.titleMedium, color = semantic.healthy)
                                Text(text = strings.workloadDoneTasksLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                val avgText = stats.avgReviewScore?.let { String.format(Locale.US, "%.1f/10", it) } ?: "—"
                                Text(text = avgText, style = MaterialTheme.typography.titleMedium)
                                Text(text = strings.workloadAvgScoreLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.weight(1f)) {
                                val tokText = if (stats.totalTokens >= 1_000) {
                                    String.format(Locale.US, "%.1fk", stats.totalTokens / 1000.0)
                                } else {
                                    "${stats.totalTokens}"
                                }
                                Text(
                                    text = tokText,
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Text(text = strings.totalTokensLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                        }
                    }
                }

                // Phase H Capability Profile & Hermes Trust Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("employee_capability_card")
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        val isAr = language == AppLanguage.AR
                        val totalTasks = stats.activeTasks + stats.completedTasks
                        val successRatePct = if (totalTasks > 0) (stats.completedTasks * 100) / totalTasks else 100
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (isAr) "ملف القدرات والتنفيذ" else "Capability Profile",
                                style = MaterialTheme.typography.titleSmall
                            )
                            Surface(
                                color = if (employee.engine == "HERMES") {
                                    MaterialTheme.colorScheme.tertiaryContainer
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                },
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(
                                    text = employee.engine,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Text(
                            text = if (isAr) {
                                "نسبة الإنجاز: $successRatePct% · الأدوات المسموحة: ${tools.size} · المرجع: ${employee.engineRef ?: "افتراضي"}"
                            } else {
                                "Success rate: $successRatePct% · Allowed tools: ${tools.size} · Ref: ${employee.engineRef ?: "default"}"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isAr) "موثوق لخادم هيرمس (Trusted for Hermes)" else "Trusted for Hermes",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                Text(
                                    text = if (isAr) "يسمح بتشغيل هذا الموظف عبر خادم Hermes عن بُعد" else "Allows delegating runs for this employee to Hermes",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Switch(
                                checked = employee.hermesTrusted,
                                onCheckedChange = { onToggleHermesTrusted(employee.id, it) },
                                modifier = Modifier.testTag("employee_hermes_trusted_switch")
                            )
                        }
                    }
                }

                // Rewards & Motivation Card
                val rewards = stats.rewardProfile
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("employee_rewards_card")
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "🏆 الجوائز والتحفيز (المستوى ${rewards?.level ?: 1})",
                                style = MaterialTheme.typography.titleSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Surface(
                                color = MaterialTheme.colorScheme.primary,
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(
                                    text = "${rewards?.totalXp ?: 0} XP",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                )
                            }
                        }
                        Text(
                            text = "الرتبة: ${rewards?.rankTitle ?: "Junior Specialist"}",
                            style = MaterialTheme.typography.labelMedium
                        )
                        if (rewards == null || rewards.badges.isEmpty()) {
                            Text(
                                text = "ينتظر أول وسام: أنجز المهام بسرعة أو حلّ الأعطال لكسب النقاط والأوسمة!",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                rewards.badges.forEach { badge ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surface,
                                        shape = MaterialTheme.shapes.small
                                    ) {
                                        Text(
                                            text = "${badge.iconEmoji} ${badge.titleAr} (+${badge.xpBonus} XP)",
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Model & Fallback Routing Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${strings.primaryModelLabel}: ${primaryProviderName ?: strings.companyDefaultOption} / ${employee.modelId ?: data.defaultModel.modelId ?: "—"}",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        Text(
                            text = "${strings.fallbackModelLabel}: ${fallbackProviderName ?: strings.noFallbackOption} / ${employee.fallbackModelId ?: "—"}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${strings.temperatureLabel}: ${String.format(Locale.US, "%.2f", employee.temperature)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                // Expertise & Tools
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = strings.expertiseLabel, style = MaterialTheme.typography.titleSmall)
                        expertise.forEach { skill ->
                            Text(text = "• $skill", style = MaterialTheme.typography.bodySmall)
                        }
                        Spacer(modifier = Modifier.height(4.dp))
                        Text(text = strings.allowedToolsLabel, style = MaterialTheme.typography.titleSmall)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            if (tools.isEmpty()) {
                                Text("None", style = MaterialTheme.typography.bodySmall)
                            } else {
                                tools.forEach { tool ->
                                    Surface(
                                        color = MaterialTheme.colorScheme.surfaceVariant,
                                        shape = MaterialTheme.shapes.small
                                    ) {
                                        Text(
                                            text = tool,
                                            style = MaterialTheme.typography.labelSmall,
                                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Role Prompt & Authority
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(text = strings.rolePromptLabel, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = employee.rolePrompt,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                if (memories.isNotEmpty()) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Text(text = "Private Memory (${memories.size})", style = MaterialTheme.typography.titleSmall)
                            memories.take(10).forEach { mem ->
                                Text(text = "[${mem.kind}] ${mem.content}", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }

            if (showEditor) {
                EmployeeEditorDialog(
                    strings = strings,
                    existing = employee,
                    initialDepartmentId = employee.departmentId,
                    departments = data.departments,
                    allEmployees = data.employees,
                    providers = data.llmProviders,
                    onDismiss = { showEditor = false },
                    onSave = onSaveEmployee
                )
            }

            if (showMoveDialog) {
                MoveEmployeeDialog(
                    strings = strings,
                    employee = employee,
                    departments = data.departments,
                    onDismiss = { showMoveDialog = false },
                    onConfirm = { targetDept -> onMoveEmployee(employee.id, targetDept, null) }
                )
            }
        }
    }
}
