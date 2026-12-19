// Ported/adapted from NousResearch/hermes-agent cron/scheduler.py & cron/jobs.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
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
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AutomationsScreen(
    strings: AppStrings,
    uiState: AutomationsUiState,
    events: Flow<String> = emptyFlow(),
    onCreateAutomation: (String, String, String, Int, String, String?) -> Unit,
    onToggleAutomation: (String, Boolean) -> Unit,
    onRunNow: (String) -> Unit,
    onDeleteAutomation: (String) -> Unit,
    onBack: () -> Unit,
    onParseNlSchedule: (String) -> Unit = {},
    onConfirmNlSchedule: () -> Unit = {},
    onDismissNlSchedule: () -> Unit = {}
) {
    val semantic = LocalSemanticColors.current
    val snackbarHostState = remember { SnackbarHostState() }
    var tabIndex by remember { mutableIntStateOf(0) }
    var showCreateDialog by remember { mutableStateOf(false) }

    LaunchedEffect(events) {
        events.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(strings.automationsTitle, style = MaterialTheme.typography.titleMedium)
                        Text(
                            strings.automationsSubtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("automations_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = strings.backBtn)
                    }
                },
                actions = {
                    Button(
                        onClick = { showCreateDialog = true },
                        modifier = Modifier.padding(end = 8.dp).testTag("automations_add_btn")
                    ) {
                        Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.automationsAddBtn)
                    }
                }
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .testTag("screen_automations")
        ) {
            PrimaryTabRow(selectedTabIndex = tabIndex) {
                Tab(
                    selected = tabIndex == 0,
                    onClick = { tabIndex = 0 },
                    text = { Text("${strings.automationsTabJobs} (${uiState.automations.size})") }
                )
                Tab(
                    selected = tabIndex == 1,
                    onClick = { tabIndex = 1 },
                    text = { Text("${strings.automationsTabRuns} (${uiState.runs.size})") }
                )
            }

            Box(modifier = Modifier.fillMaxSize()) {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .widthIn(max = 760.dp)
                        .align(Alignment.TopCenter),
                    contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    if (tabIndex == 0) {
                        item(key = "nl_schedule_card") {
                            var nlInput by remember { mutableStateOf("") }
                            Card(
                                shape = MaterialTheme.shapes.medium,
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                            ) {
                                Column(
                                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "Natural-language schedule",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    OutlinedTextField(
                                        value = nlInput,
                                        onValueChange = { nlInput = it },
                                        placeholder = { Text("e.g. every weekday at 9 send me a news digest on Telegram") },
                                        singleLine = true,
                                        modifier = Modifier.fillMaxWidth().testTag("nl_schedule_input")
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.End
                                    ) {
                                        Button(
                                            enabled = nlInput.isNotBlank() && !uiState.isParsingNl,
                                            onClick = { onParseNlSchedule(nlInput) },
                                            modifier = Modifier.testTag("nl_schedule_parse_btn")
                                        ) {
                                            Text(if (uiState.isParsingNl) "Parsing..." else "Preview cron")
                                        }
                                    }
                                    uiState.nlProposal?.let { prop ->
                                        Surface(
                                            shape = MaterialTheme.shapes.small,
                                            color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f),
                                            modifier = Modifier.fillMaxWidth().testTag("nl_schedule_preview")
                                        ) {
                                            Column(
                                                modifier = Modifier.padding(10.dp),
                                                verticalArrangement = Arrangement.spacedBy(4.dp)
                                            ) {
                                                Text(prop.humanSummary, style = MaterialTheme.typography.labelLarge)
                                                Text("Cron: ${prop.cronExpression} • Delivery: ${prop.deliveryTarget}", style = MaterialTheme.typography.labelSmall)
                                                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                                    Button(
                                                        onClick = {
                                                            onConfirmNlSchedule()
                                                            nlInput = ""
                                                        },
                                                        modifier = Modifier.testTag("nl_schedule_confirm_btn")
                                                    ) {
                                                        Text("Confirm")
                                                    }
                                                    TextButton(onClick = onDismissNlSchedule) {
                                                        Text(strings.cancelBtn)
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                        if (uiState.automations.isEmpty()) {
                            item {
                                Card(
                                    shape = MaterialTheme.shapes.medium,
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(24.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Icon(Icons.Outlined.Schedule, null, Modifier.size(36.dp), tint = MaterialTheme.colorScheme.primary)
                                        Text(strings.automationsEmptyTitle, style = MaterialTheme.typography.titleSmall)
                                        Text(
                                            strings.automationsEmptySubtitle,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        } else {
                            items(uiState.automations, key = { it.id }) { auto ->
                                Card(
                                    shape = MaterialTheme.shapes.medium,
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(14.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(auto.title, style = MaterialTheme.typography.titleSmall)
                                                Text(
                                                    text = "${auto.scheduleKind} • ${auto.intervalHours}h • -> ${auto.deliveryTarget}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Switch(
                                                checked = auto.enabled,
                                                onCheckedChange = { onToggleAutomation(auto.id, it) }
                                            )
                                        }
                                        Text(auto.prompt, style = MaterialTheme.typography.bodySmall)
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Surface(
                                                color = if (auto.lastStatus == "FAILED") semantic.danger.copy(alpha = 0.14f)
                                                else MaterialTheme.colorScheme.secondaryContainer,
                                                shape = MaterialTheme.shapes.small
                                            ) {
                                                Text(
                                                    text = auto.lastStatus,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                            Row {
                                                OutlinedButton(
                                                    onClick = { onRunNow(auto.id) },
                                                    modifier = Modifier.testTag("run_now_${auto.id}")
                                                ) {
                                                    Icon(Icons.Outlined.PlayArrow, null, Modifier.size(16.dp))
                                                    Spacer(Modifier.width(4.dp))
                                                    Text(strings.automationsRunNowBtn)
                                                }
                                                IconButton(onClick = { onDeleteAutomation(auto.id) }) {
                                                    Icon(Icons.Outlined.Delete, contentDescription = strings.deleteBtn)
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    } else {
                        if (uiState.runs.isEmpty()) {
                            item {
                                Text(
                                    text = "No automation runs recorded yet.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        } else {
                            items(uiState.runs, key = { it.id }) { run ->
                                val timeText = remember(run.startedAt) {
                                    SimpleDateFormat("MM-dd HH:mm", Locale.US).format(Date(run.startedAt))
                                }
                                Card(
                                    shape = MaterialTheme.shapes.medium,
                                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                                ) {
                                    Column(
                                        modifier = Modifier.fillMaxWidth().padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween
                                        ) {
                                            Text("${run.status} • ${run.deliveryStatus}", style = MaterialTheme.typography.labelMedium)
                                            Text(timeText, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        }
                                        Text(run.summary, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    if (showCreateDialog) {
        var title by remember { mutableStateOf("") }
        var prompt by remember { mutableStateOf("") }
        var hoursText by remember { mutableStateOf("24") }
        var scheduleKind by remember { mutableStateOf("PERIODIC_HOURS") }
        var delivery by remember { mutableStateOf("NOTIFICATION") }
        var targetEmpId by remember { mutableStateOf(uiState.employees.firstOrNull { it.id == "emp_coo" }?.id ?: uiState.employees.firstOrNull()?.id) }

        AlertDialog(
            onDismissRequest = { showCreateDialog = false },
            title = { Text(strings.automationsAddBtn) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = title,
                        onValueChange = { title = it },
                        label = { Text(strings.planTitleLabel) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("input_auto_title")
                    )
                    OutlinedTextField(
                        value = prompt,
                        onValueChange = { prompt = it },
                        label = { Text(strings.automationsPromptLabel) },
                        minLines = 3,
                        modifier = Modifier.fillMaxWidth().testTag("input_auto_prompt")
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = hoursText,
                            onValueChange = { hoursText = it },
                            label = { Text(strings.automationsIntervalLabel) },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("PERIODIC_HOURS", "DAILY", "ONE_SHOT").forEach { kind ->
                            FilterChip(
                                selected = scheduleKind == kind,
                                onClick = { scheduleKind = kind },
                                label = { Text(kind) }
                            )
                        }
                    }
                    Text(strings.automationsDeliveryLabel, style = MaterialTheme.typography.labelSmall)
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("IN_APP", "NOTIFICATION", "TELEGRAM", "FILE", "BRIDGE").forEach { target ->
                            FilterChip(
                                selected = delivery == target,
                                onClick = { delivery = target },
                                label = { Text(target) }
                            )
                        }
                    }
                }
            },
            confirmButton = {
                Button(
                    enabled = title.isNotBlank() && prompt.isNotBlank(),
                    onClick = {
                        onCreateAutomation(
                            title,
                            prompt,
                            scheduleKind,
                            hoursText.toIntOrNull()?.coerceIn(1, 720) ?: 24,
                            delivery,
                            targetEmpId
                        )
                        showCreateDialog = false
                    },
                    modifier = Modifier.testTag("save_auto_dialog_btn")
                ) {
                    Text(strings.saveBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showCreateDialog = false }) { Text(strings.cancelBtn) }
            }
        )
    }
}
