package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.AssistChip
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
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.domain.learning.ReflectionService

/**
 * Learning Inbox UI (Phase D6): review/accept/edit/reject/rollback reflection & curator items,
 * toggle Learning mode (Review / Auto-low-risk) & Low-cost mode, and forget memory entries.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LearningInboxScreen(
    state: LearningInboxUiState,
    onBack: () -> Unit,
    onOpenRun: (String) -> Unit,
    onFilterChange: (String) -> Unit,
    onToggleLearningMode: (Boolean) -> Unit,
    onToggleLowCostMode: (Boolean) -> Unit,
    onAccept: (String, String?) -> Unit,
    onReject: (String) -> Unit,
    onRollback: (String) -> Unit,
    onForgetQueryChange: (String) -> Unit,
    onForgetSubmit: () -> Unit
) {
    var editingItem by remember { mutableStateOf<LearningInboxItem?>(null) }
    var editedText by remember { mutableStateOf("") }

    val filtered = remember(state.items, state.filterStatus) {
        if (state.filterStatus == "ALL") state.items
        else state.items.filter { it.entity.status == state.filterStatus }
    }
    val groupedByRun = remember(filtered) {
        filtered.groupBy { it.entity.runId }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.learning_inbox_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("learning_inbox_back")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .widthIn(max = 720.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item(key = "controls") {
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.learning_mode_label), style = MaterialTheme.typography.titleSmall)
                                Text(
                                    text = if (state.learningMode == ReflectionService.MODE_AUTO_LOW_RISK)
                                        stringResource(R.string.learning_mode_auto_desc)
                                    else stringResource(R.string.learning_mode_review_desc),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            Switch(
                                checked = state.learningMode == ReflectionService.MODE_AUTO_LOW_RISK,
                                onCheckedChange = onToggleLearningMode,
                                modifier = Modifier.testTag("learning_mode_toggle")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(stringResource(R.string.low_cost_mode_label), style = MaterialTheme.typography.titleSmall)
                                Text(stringResource(R.string.low_cost_mode_desc), style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(
                                checked = state.lowCostMode,
                                onCheckedChange = onToggleLowCostMode,
                                modifier = Modifier.testTag("low_cost_mode_toggle")
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = state.forgetQuery,
                                onValueChange = onForgetQueryChange,
                                label = { Text(stringResource(R.string.forget_label)) },
                                singleLine = true,
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("learning_forget_input")
                            )
                            OutlinedButton(
                                onClick = onForgetSubmit,
                                modifier = Modifier.testTag("learning_forget_button")
                            ) {
                                Text(stringResource(R.string.forget_action))
                            }
                        }
                        state.statusMessage?.let { msg ->
                            Text(msg, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
                        }
                    }
                }
            }

            item(key = "filters") {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(listOf("ALL", "PENDING", "APPLIED", "REJECTED", "ROLLED_BACK")) { f ->
                        FilterChip(
                            selected = state.filterStatus == f,
                            onClick = { onFilterChange(f) },
                            label = { Text(f) },
                            modifier = Modifier.testTag("learning_filter_$f")
                        )
                    }
                }
            }

            if (groupedByRun.isEmpty()) {
                item(key = "empty") {
                    Text(
                        text = stringResource(R.string.learning_inbox_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.padding(vertical = 24.dp)
                    )
                }
            } else {
                groupedByRun.forEach { (runId, itemsForRun) ->
                    item(key = "run_hdr_$runId") {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "Run ${runId.take(12)}",
                                style = MaterialTheme.typography.labelLarge
                            )
                            TextButton(
                                onClick = { onOpenRun(runId) },
                                modifier = Modifier.testTag("learning_open_run_$runId")
                            ) {
                                Text(stringResource(R.string.open_run_inspector))
                            }
                        }
                    }
                    items(itemsForRun, key = { it.entity.id }) { item ->
                        LearningEventCard(
                            item = item,
                            onAccept = { onAccept(item.entity.id, null) },
                            onEdit = {
                                editingItem = item
                                editedText = item.payload.newText
                            },
                            onReject = { onReject(item.entity.id) },
                            onRollback = { onRollback(item.entity.id) }
                        )
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }

    editingItem?.let { current ->
        AlertDialog(
            onDismissRequest = { editingItem = null },
            title = { Text(current.payload.title) },
            text = {
                OutlinedTextField(
                    value = editedText,
                    onValueChange = { editedText = it },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("learning_edit_field"),
                    minLines = 3
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        onAccept(current.entity.id, editedText)
                        editingItem = null
                    },
                    modifier = Modifier.testTag("learning_edit_save")
                ) {
                    Text(stringResource(R.string.accept_action))
                }
            },
            dismissButton = {
                TextButton(onClick = { editingItem = null }) {
                    Text(stringResource(R.string.cancel_action))
                }
            }
        )
    }
}

@Composable
private fun LearningEventCard(
    item: LearningInboxItem,
    onAccept: () -> Unit,
    onEdit: () -> Unit,
    onReject: () -> Unit,
    onRollback: () -> Unit
) {
    val e = item.entity
    val p = item.payload
    Card(
        modifier = Modifier
            .fillMaxWidth()
            .testTag("learning_card_${e.id}")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(p.title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
                AssistChip(
                    onClick = {},
                    label = { Text("${e.kind} • ${e.risk}") }
                )
            }
            Text("Status: ${e.status} • Source: ${p.source}", style = MaterialTheme.typography.labelSmall)
            if (p.reason.isNotBlank()) {
                Text(p.reason, style = MaterialTheme.typography.bodySmall)
            }
            if (p.oldText.isNotBlank()) {
                Text(
                    text = "- ${p.oldText.take(240)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.error
                )
            }
            if (p.newText.isNotBlank()) {
                Text(
                    text = "+ ${p.newText.take(240)}",
                    style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (e.status == "PENDING") {
                    Button(onClick = onAccept, modifier = Modifier.testTag("learning_accept_${e.id}")) {
                        Text(stringResource(R.string.accept_action))
                    }
                    OutlinedButton(onClick = onEdit, modifier = Modifier.testTag("learning_edit_${e.id}")) {
                        Text(stringResource(R.string.edit_action))
                    }
                    TextButton(onClick = onReject, modifier = Modifier.testTag("learning_reject_${e.id}")) {
                        Text(stringResource(R.string.reject_action))
                    }
                } else if (e.status == "APPLIED") {
                    OutlinedButton(onClick = onRollback, modifier = Modifier.testTag("learning_rollback_${e.id}")) {
                        Text(stringResource(R.string.rollback_action))
                    }
                }
            }
        }
    }
}
