package com.example.ui.screens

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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Analytics
import androidx.compose.material.icons.outlined.History
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.data.room.dao.UsageBreakdownRow
import com.example.data.room.entity.AuditLogEntity
import com.example.ui.theme.AppStrings
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun AuditLogScreen(
    strings: AppStrings,
    uiState: AuditAndUsageUiState,
    onBack: () -> Unit
) {
    var selectedTab by remember { mutableIntStateOf(0) }
    var searchQuery by remember { mutableStateOf("") }
    var actionFilter by remember { mutableStateOf("ALL") }

    val dateFormatter = remember { SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.auditAndUsageTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("audit_back_button")) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                            contentDescription = strings.backBtn
                        )
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                    SegmentedButton(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        shape = SegmentedButtonDefaults.itemShape(0, 2),
                        icon = { Icon(Icons.Outlined.History, null) },
                        modifier = Modifier.testTag("tab_audit_logs")
                    ) {
                        Text(strings.auditTabLogs)
                    }
                    SegmentedButton(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        shape = SegmentedButtonDefaults.itemShape(1, 2),
                        icon = { Icon(Icons.Outlined.Analytics, null) },
                        modifier = Modifier.testTag("tab_usage_cost")
                    ) {
                        Text(strings.usageTabCost)
                    }
                }

                if (selectedTab == 0) {
                    OutlinedTextField(
                        value = searchQuery,
                        onValueChange = { searchQuery = it },
                        label = { Text(strings.auditSearchHint) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("audit_search_input")
                    )

                    val categories = listOf("ALL", "PROJECT", "TASK", "SERVICE", "PORTABILITY")
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        categories.forEach { cat ->
                            FilterChip(
                                selected = actionFilter == cat,
                                onClick = { actionFilter = cat },
                                label = { Text(cat) }
                            )
                        }
                    }

                    val filtered = remember(uiState.auditLogs, searchQuery, actionFilter) {
                        uiState.auditLogs.filter { log ->
                            val matchesCat = actionFilter == "ALL" ||
                                log.action.contains(actionFilter, ignoreCase = true) ||
                                (actionFilter == "SERVICE" && (log.action.contains("WORKMANAGER") || log.action.contains("BUDGET")))
                            val q = searchQuery.trim()
                            val matchesQuery = q.isEmpty() ||
                                log.action.contains(q, ignoreCase = true) ||
                                log.actor.contains(q, ignoreCase = true) ||
                                log.detail.contains(q, ignoreCase = true)
                            matchesCat && matchesQuery
                        }
                    }

                    if (filtered.isEmpty()) {
                        Text(
                            text = strings.auditEmptyHint,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(vertical = 24.dp)
                        )
                    } else {
                        LazyColumn(
                            modifier = Modifier.fillMaxSize(),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            items(filtered, key = { it.id }) { log ->
                                AuditLogCard(log, dateFormatter.format(Date(log.createdAt)))
                            }
                            item { Spacer(Modifier.height(16.dp)) }
                        }
                    }
                } else {
                    LazyColumn(
                        modifier = Modifier.fillMaxSize(),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        item {
                            Card(
                                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer)
                            ) {
                                Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = strings.totalTokensLabel,
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    val tokFormatted = if (uiState.totalTokens >= 1_000) {
                                        String.format(Locale.US, "%,d (%.1fk Tokens)", uiState.totalTokens, uiState.totalTokens / 1000.0)
                                    } else {
                                        "${uiState.totalTokens} Tokens"
                                    }
                                    Text(
                                        text = tokFormatted,
                                        style = MaterialTheme.typography.headlineMedium,
                                        fontFamily = FontFamily.Monospace,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer
                                    )
                                    Text(
                                        text = "${strings.totalSpendLabel}: \$${String.format(Locale.US, "%.4f", uiState.totalSpendUsd)}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer.copy(alpha = 0.78f)
                                    )
                                }
                            }
                        }

                        item {
                            UsageGroupSection(
                                title = strings.usageByProjectTitle,
                                rows = uiState.byProject,
                                resolveLabel = { id -> id?.let { uiState.projectNames[it] ?: it } ?: "Direct / Playground" }
                            )
                        }

                        item {
                            UsageGroupSection(
                                title = strings.usageByProviderTitle,
                                rows = uiState.byProvider,
                                resolveLabel = { id -> id?.let { uiState.providerNames[it] ?: it } ?: "Unknown Provider" }
                            )
                        }

                        item {
                            UsageGroupSection(
                                title = strings.usageByEmployeeTitle,
                                rows = uiState.byEmployee,
                                resolveLabel = { id -> id?.let { uiState.employeeNames[it] ?: it } ?: "Playground / System" }
                            )
                        }

                        item { Spacer(Modifier.height(16.dp)) }
                    }
                }
            }
        }
    }
}

@Composable
private fun AuditLogCard(log: AuditLogEntity, timestamp: String) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.secondaryContainer,
                    shape = MaterialTheme.shapes.small
                ) {
                    Text(
                        text = log.action,
                        style = MaterialTheme.typography.labelSmall,
                        fontFamily = FontFamily.Monospace,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                    )
                }
                Text(
                    text = "${log.actor} • $timestamp",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Text(
                text = log.detail,
                style = MaterialTheme.typography.bodySmall
            )
        }
    }
}

@Composable
private fun UsageGroupSection(
    title: String,
    rows: List<UsageBreakdownRow>,
    resolveLabel: (String?) -> String
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(text = title, style = MaterialTheme.typography.titleMedium)
            if (rows.isEmpty()) {
                Text(
                    text = "—",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            } else {
                rows.forEach { row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(text = resolveLabel(row.groupId), style = MaterialTheme.typography.bodyMedium)
                            Text(
                                text = "${row.callCount} calls • ${row.totalInTokens} in / ${row.totalOutTokens} out",
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        val rowToks = row.totalInTokens + row.totalOutTokens
                        Column(horizontalAlignment = Alignment.End) {
                            Text(
                                text = if (rowToks >= 1_000) String.format(Locale.US, "%.1fk tok", rowToks / 1000.0) else "$rowToks tok",
                                style = MaterialTheme.typography.titleSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "$" + String.format(Locale.US, "%.4f", row.totalCostUsd),
                                style = MaterialTheme.typography.labelSmall,
                                fontFamily = FontFamily.Monospace,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
