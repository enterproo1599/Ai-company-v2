package com.example.ui.screens

import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Link
import androidx.compose.material.icons.outlined.OpenInNew
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.ReviewEntity
import com.example.data.room.entity.TaskEntity
import com.example.domain.engine.TaskResultPayload
import com.example.domain.engine.ToolCallTraceEntry
import com.example.domain.models.TaskStatus
import com.example.ui.theme.AppStrings
import com.example.ui.theme.JetBrainsMonoFontFamily
import com.example.ui.theme.LocalSemanticColors
import kotlinx.serialization.json.Json
import java.util.Locale

private val traceJson = Json { ignoreUnknownKeys = true; isLenient = true }

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun TaskResultScreen(
    strings: AppStrings,
    task: TaskEntity?,
    employeesById: Map<String, EmployeeEntity>,
    reviews: List<ReviewEntity> = emptyList(),
    onUnblockTask: (String, String) -> Unit = { _, _ -> },
    onBack: () -> Unit
) {
    val semantic = LocalSemanticColors.current
    val uriHandler = LocalUriHandler.current

    val payload = remember(task?.resultJson) {
        task?.resultJson?.let { raw ->
            runCatching { traceJson.decodeFromString<TaskResultPayload>(raw) }.getOrNull()
        }
    }
    val traces = remember(task?.toolTraceJson) {
        task?.toolTraceJson?.let { raw ->
            runCatching { traceJson.decodeFromString<List<ToolCallTraceEntry>>(raw) }.getOrDefault(emptyList())
        } ?: emptyList()
    }
    val extractedUrls = remember(payload?.rawOutput, traces) {
        val urlRegex = Regex("""https?://[^\s)\]>,"']+""")
        val fromOutput = payload?.rawOutput?.let { txt ->
            urlRegex.findAll(txt).map { it.value }.toList()
        }.orEmpty()
        val fromTraces = traces.mapNotNull { entry ->
            if (entry.source.startsWith("http://") || entry.source.startsWith("https://")) entry.source else null
        }
        (fromTraces + fromOutput).distinct()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(task?.title ?: strings.taskResultTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("task_result_back")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = strings.closeBtn)
                    }
                }
            )
        },
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_task_result")
    ) { padding ->
        if (task == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(text = strings.noResultYetHint, style = MaterialTheme.typography.bodyMedium)
            }
            return@Scaffold
        }

        val ownerName = task.ownerId?.let { employeesById[it]?.name ?: it } ?: "—"
        val reviewerName = task.reviewerId?.let { employeesById[it]?.name ?: it } ?: "—"

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .testTag("task_result_list"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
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
                            Text(text = task.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Surface(color = MaterialTheme.colorScheme.primaryContainer, shape = MaterialTheme.shapes.small) {
                                Text(
                                    text = task.status.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        Text(text = task.description, style = MaterialTheme.typography.bodySmall)
                        Text(
                            text = "${strings.planOwnerLabel}: $ownerName • ${strings.planReviewerLabel}: $reviewerName • ${strings.planRiskLabel}: ${task.riskLevel.name}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Text(
                            text = "${strings.planCriteriaLabel}: ${task.acceptanceCriteria}",
                            style = MaterialTheme.typography.labelSmall
                        )
                        if (payload != null) {
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                MetricChip("Model: ${payload.modelUsed}" + if (payload.usedFallback) " (fallback)" else "")
                                MetricChip("Steps: ${payload.stepsTaken}")
                                MetricChip("التكلفة: ${payload.formattedTokens()} Tokens")
                                MetricChip("Tokens: ${payload.totalInTokens} In / ${payload.totalOutTokens} Out")
                                MetricChip("USD: \$${String.format(Locale.US, "%.4f", payload.totalCostUsd)}")
                            }
                        }
                        if (!task.blockedReason.isNullOrBlank()) {
                            Surface(
                                color = semantic.danger.copy(alpha = 0.14f),
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(modifier = Modifier.padding(10.dp), verticalAlignment = Alignment.CenterVertically) {
                                    Icon(Icons.Outlined.WarningAmber, null, tint = semantic.danger, modifier = Modifier.size(18.dp))
                                    Spacer(Modifier.width(8.dp))
                                    Text(
                                        text = "${strings.taskBlockedLabel}: ${task.blockedReason}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = semantic.danger
                                    )
                                }
                            }
                        }
                        if (task.status == TaskStatus.Blocked) {
                            OutlinedButton(
                                onClick = { onUnblockTask(task.projectId, task.id) },
                                modifier = Modifier.testTag("task_result_unblock_btn")
                            ) {
                                Text(strings.taskUnblockRetryBtn)
                            }
                        }
                    }
                }
            }

            // Hermes Brain Reasoning & Employee Planning Thoughts
            if (payload != null && payload.thoughts.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.35f)
                        ),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("task_result_thoughts_card")
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.Psychology,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(20.dp)
                                )
                                Spacer(Modifier.width(8.dp))
                                Text(
                                    text = "تفكير وتخطيط الموظف (Hermes Brain Reasoning)",
                                    style = MaterialTheme.typography.titleSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            payload.thoughts.forEachIndexed { idx, thought ->
                                Surface(
                                    color = MaterialTheme.colorScheme.surface.copy(alpha = 0.9f),
                                    shape = MaterialTheme.shapes.small,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(
                                            text = "خطوة التفكير #${idx + 1}:",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.secondary
                                        )
                                        Text(
                                            text = thought,
                                            style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Output Template Sections
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("task_result_output_card")
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(text = strings.outputTemplateSectionLabel, style = MaterialTheme.typography.titleSmall)
                        if (payload == null) {
                            Text(
                                text = strings.noResultYetHint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            Text(
                                text = payload.rawOutput,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }

            // Sources & URLs
            if (extractedUrls.isNotEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("task_result_sources_card")
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Link, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(text = strings.sourcesSectionLabel, style = MaterialTheme.typography.titleSmall)
                            }
                            extractedUrls.forEach { url ->
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { runCatching { uriHandler.openUri(url) } }
                                        .padding(vertical = 4.dp)
                                ) {
                                    Text(
                                        text = url,
                                        style = MaterialTheme.typography.labelSmall.copy(textDecoration = TextDecoration.Underline),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Icon(Icons.Outlined.OpenInNew, null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(14.dp))
                                }
                            }
                        }
                    }
                }
            }

            // Tool Execution Trace
            item {
                Text(
                    text = "${strings.toolTraceSectionLabel} (${traces.size})",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            if (traces.isEmpty()) {
                item {
                    Text(
                        text = "—",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                itemsIndexed(traces) { idx, trace ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("tool_trace_item_$idx")
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Icon(
                                        imageVector = if (trace.success) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                                        contentDescription = null,
                                        tint = if (trace.success) semantic.healthy else semantic.danger,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(Modifier.width(6.dp))
                                    Text(
                                        text = "#${trace.step} ${trace.tool}",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                }
                                Text(
                                    text = "${trace.durationMs} ms",
                                    style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Text(
                                text = "Source: ${trace.source}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "Args: ${trace.argumentsJson}",
                                style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!trace.thought.isNullOrBlank()) {
                                Surface(
                                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f),
                                    shape = MaterialTheme.shapes.extraSmall,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Text(
                                        text = "تفكير الموظف: ${trace.thought}",
                                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = JetBrainsMonoFontFamily),
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier.padding(6.dp)
                                    )
                                }
                            }
                            if (trace.outputPreview.isNotBlank()) {
                                Text(
                                    text = trace.outputPreview,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }

            // Review Verdicts (populated cleanly once Phase 5B writes ReviewEntity rows)
            if (reviews.isNotEmpty()) {
                item {
                    Text(text = "Reviews (${reviews.size})", style = MaterialTheme.typography.titleSmall)
                }
                itemsIndexed(reviews) { idx, rev ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("review_item_$idx")
                    ) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${rev.tier.name} • ${rev.reviewerId ?: "Reviewer"}", style = MaterialTheme.typography.labelLarge)
                                Text(
                                    text = "${rev.verdict} (${String.format(Locale.US, "%.1f", rev.average)})",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = if (rev.verdict == "PASS") semantic.healthy else semantic.warning
                                )
                            }
                            Text(
                                text = "Acc ${rev.accuracy} | Comp ${rev.completeness} | Use ${rev.usability} | Prof ${rev.professionalism}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(16.dp)) }
        }
    }
}

@Composable
private fun MetricChip(label: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall.copy(fontFamily = JetBrainsMonoFontFamily),
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
