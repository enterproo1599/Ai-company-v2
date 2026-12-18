// Ported/adapted from NousResearch/hermes-agent agent/activity_tracking.py & hermes_cli/status.py
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.Memory
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.ApprovalEntity
import com.example.data.room.entity.OperationEventEntity
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private val OPERATION_CATEGORIES = listOf(
    "ALL", "THOUGHT", "REWARD", "TURN", "TOOL", "SKILL", "MEMORY", "DELEGATION", "MCP", "AUTOMATION", "TERMUX", "BRIDGE", "APPROVAL"
)

@Composable
fun OperationsScreen(
    strings: AppStrings,
    uiState: OperationsUiState,
    events: Flow<String> = emptyFlow(),
    onSelectCategory: (String) -> Unit,
    onSearchQueryChange: (String) -> Unit,
    onDecideApproval: (ApprovalEntity, Boolean) -> Unit,
    onClearLog: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenAutomations: () -> Unit,
    onAddMemoryEntry: (String, String) -> Unit,
    onOpenTerminal: () -> Unit = {}
) {
    val semantic = LocalSemanticColors.current
    val snackbarHostState = remember { SnackbarHostState() }
    var showMemoryCard by remember { mutableStateOf(false) }
    var newMemoryText by remember { mutableStateOf("") }
    var newMemoryTarget by remember { mutableStateOf("memory") }

    LaunchedEffect(events) {
        events.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_operations")
    ) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp)
                .align(Alignment.TopCenter),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Card(
                    shape = MaterialTheme.shapes.medium,
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh
                    )
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.MonitorHeart,
                                    contentDescription = strings.operationsTitle,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(strings.operationsTitle, style = MaterialTheme.typography.titleMedium)
                                    Text(
                                        strings.operationsSubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (uiState.runningCount > 0) {
                                Surface(
                                    color = semantic.healthy.copy(alpha = 0.16f),
                                    shape = MaterialTheme.shapes.small
                                ) {
                                    Row(
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Bolt,
                                            contentDescription = strings.operationsRunningNowLabel,
                                            tint = semantic.healthy,
                                            modifier = Modifier.size(14.dp)
                                        )
                                        Spacer(Modifier.width(4.dp))
                                        Text(
                                            text = "${uiState.runningCount} ${strings.operationsRunningNowLabel}",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = semantic.healthy
                                        )
                                    }
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenSkills,
                                modifier = Modifier.weight(1f).testTag("ops_open_skills_btn")
                            ) {
                                Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("${strings.hermesOpenSkillsBtn} (${uiState.activeSkills.size})", maxLines = 1)
                            }
                            OutlinedButton(
                                onClick = onOpenAutomations,
                                modifier = Modifier.weight(1f).testTag("ops_open_automations_btn")
                            ) {
                                Icon(Icons.Outlined.Schedule, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(strings.hermesOpenAutomationsBtn, maxLines = 1)
                            }
                        }
                        Button(
                            onClick = onOpenTerminal,
                            modifier = Modifier.fillMaxWidth().testTag("ops_open_terminal_btn")
                        ) {
                            Icon(Icons.Outlined.Terminal, null, Modifier.size(16.dp))
                            Spacer(Modifier.width(6.dp))
                            Text(strings.terminalOpenBtn, maxLines = 1)
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = { showMemoryCard = !showMemoryCard },
                                modifier = Modifier.testTag("ops_toggle_memory_btn")
                            ) {
                                Icon(Icons.Outlined.Memory, null, Modifier.size(16.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    "${strings.operationsMemorySummaryTitle} (${uiState.memorySnapshot.memoryEntries.size + uiState.memorySnapshot.userProfileEntries.size})"
                                )
                            }
                            if (uiState.allEvents.isNotEmpty()) {
                                TextButton(
                                    onClick = onClearLog,
                                    modifier = Modifier.testTag("ops_clear_btn")
                                ) {
                                    Icon(Icons.Outlined.DeleteOutline, null, Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(strings.operationsClearBtn)
                                }
                            }
                        }
                    }
                }
            }

            if (showMemoryCard) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.fillMaxWidth().padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(strings.operationsMemorySummaryTitle, style = MaterialTheme.typography.titleSmall)
                            if (uiState.memorySnapshot.memoryEntries.isEmpty() && uiState.memorySnapshot.userProfileEntries.isEmpty()) {
                                Text(
                                    "MEMORY & USER profile are currently empty.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            } else {
                                uiState.memorySnapshot.memoryEntries.forEach { entry ->
                                    Text("• [MEMORY] $entry", style = MaterialTheme.typography.bodySmall)
                                }
                                uiState.memorySnapshot.userProfileEntries.forEach { entry ->
                                    Text("• [USER] $entry", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                                }
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                FilterChip(
                                    selected = newMemoryTarget == "memory",
                                    onClick = { newMemoryTarget = "memory" },
                                    label = { Text("MEMORY") }
                                )
                                FilterChip(
                                    selected = newMemoryTarget == "user",
                                    onClick = { newMemoryTarget = "user" },
                                    label = { Text("USER") }
                                )
                            }
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                OutlinedTextField(
                                    value = newMemoryText,
                                    onValueChange = { newMemoryText = it },
                                    placeholder = { Text("Pin durable rule or preference...") },
                                    singleLine = true,
                                    modifier = Modifier.weight(1f)
                                )
                                Button(
                                    enabled = newMemoryText.isNotBlank(),
                                    onClick = {
                                        onAddMemoryEntry(newMemoryTarget, newMemoryText.trim())
                                        newMemoryText = ""
                                    }
                                ) {
                                    Text(strings.saveBtn)
                                }
                            }
                        }
                    }
                }
            }

            if (uiState.pendingApprovals.isNotEmpty()) {
                item {
                    Text(
                        text = "${strings.operationsPendingApprovalsTitle} (${uiState.pendingApprovals.size})",
                        style = MaterialTheme.typography.titleSmall,
                        color = semantic.warning
                    )
                }
                items(uiState.pendingApprovals, key = { it.id }) { approval ->
                    PendingApprovalCard(
                        strings = strings,
                        approval = approval,
                        onApprove = { onDecideApproval(approval, true) },
                        onReject = { onDecideApproval(approval, false) }
                    )
                }
            }

            item {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = uiState.searchQuery,
                        onValueChange = onSearchQueryChange,
                        leadingIcon = { Icon(Icons.Outlined.Search, contentDescription = null) },
                        placeholder = { Text(strings.operationsSearchHint) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("ops_search_input")
                    )
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        OPERATION_CATEGORIES.forEach { cat ->
                            FilterChip(
                                selected = uiState.selectedCategory == cat,
                                onClick = { onSelectCategory(cat) },
                                label = { Text(cat, maxLines = 1) },
                                modifier = Modifier.testTag("ops_filter_$cat")
                            )
                        }
                    }
                }
            }

            if (uiState.filteredEvents.isEmpty()) {
                item {
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(28.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Terminal,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(40.dp)
                            )
                            Text(strings.operationsEmptyTitle, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = strings.operationsEmptySubtitle,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            } else {
                items(uiState.filteredEvents, key = { it.id }) { ev ->
                    OperationEventCard(event = ev)
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}

@Composable
private fun PendingApprovalCard(
    strings: AppStrings,
    approval: ApprovalEntity,
    onApprove: () -> Unit,
    onReject: () -> Unit
) {
    val semantic = LocalSemanticColors.current
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = semantic.warning.copy(alpha = 0.10f)
        )
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = approval.kind.name,
                    style = MaterialTheme.typography.labelMedium,
                    color = semantic.warning
                )
                Text(
                    text = approval.id,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = approval.note ?: "Awaiting Chairman decision",
                style = MaterialTheme.typography.bodyMedium
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = onReject,
                    modifier = Modifier.testTag("reject_approval_${approval.id}")
                ) {
                    Icon(Icons.Outlined.Close, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.crRejectBtn)
                }
                Spacer(Modifier.width(8.dp))
                Button(
                    onClick = onApprove,
                    modifier = Modifier.testTag("approve_approval_${approval.id}")
                ) {
                    Icon(Icons.Outlined.Check, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.crApproveBtn)
                }
            }
        }
    }
}

@Composable
private fun OperationEventCard(event: OperationEventEntity) {
    val semantic = LocalSemanticColors.current
    var expanded by remember(event.id) { mutableStateOf(false) }
    val timeText = remember(event.createdAt) {
        SimpleDateFormat("HH:mm:ss", Locale.US).format(Date(event.createdAt))
    }
    val statusColor: Color = when (event.status) {
        "RUNNING" -> MaterialTheme.colorScheme.primary
        "SUCCESS" -> semantic.healthy
        "WARNING", "PENDING_APPROVAL" -> semantic.warning
        "FAILED" -> semantic.danger
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }

    val cardContainerColor = when (event.category) {
        "THOUGHT" -> MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        "REWARD" -> semantic.healthy.copy(alpha = 0.14f)
        else -> MaterialTheme.colorScheme.surface
    }
    val categoryBadgeColor = when (event.category) {
        "THOUGHT" -> MaterialTheme.colorScheme.primaryContainer
        "REWARD" -> semantic.healthy.copy(alpha = 0.24f)
        else -> MaterialTheme.colorScheme.secondaryContainer
    }

    Card(
        onClick = { expanded = !expanded },
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = cardContainerColor)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        color = categoryBadgeColor,
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = when (event.category) {
                                "THOUGHT" -> "🧠 THOUGHT"
                                "REWARD" -> "🏆 REWARD"
                                else -> event.category
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSecondaryContainer,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                    Surface(
                        color = statusColor.copy(alpha = 0.14f),
                        shape = MaterialTheme.shapes.small
                    ) {
                        Text(
                            text = event.status,
                            style = MaterialTheme.typography.labelSmall,
                            color = statusColor,
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    if (event.durationMs > 0L) {
                        Text(
                            text = "${event.durationMs}ms",
                            style = MaterialTheme.typography.labelSmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Text(
                        text = timeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Text(
                text = event.title,
                style = MaterialTheme.typography.titleSmall,
                maxLines = if (expanded) 4 else 2,
                overflow = TextOverflow.Ellipsis
            )

            AnimatedVisibility(visible = expanded || event.detail.isNotBlank()) {
                Text(
                    text = event.detail,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = if (expanded) 12 else 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
