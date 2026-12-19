package com.example.ui.components.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Difference
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.engine.ToolCapabilityClassifier
import com.example.ui.theme.LocalSemanticColors

enum class StepKind {
    THOUGHT,
    TOOL,
    READ_GROUP
}

data class AgentStepItem(
    val id: String,
    val step: Int,
    val kind: StepKind = StepKind.TOOL,
    val title: String,
    val argumentsJson: String = "",
    val outputPreview: String = "",
    val offloadedPath: String? = null,
    val durationMs: Long = 0L,
    val success: Boolean = true,
    val exitCode: Int? = null,
    val isRunning: Boolean = false,
    val unifiedDiff: String? = null,
    val groupedChildren: List<AgentStepItem> = emptyList()
)

/**
 * Collapses consecutive read-only tool calls (e.g. file.read, file.glob, web.read)
 * into a single grouped step row ("Read N files") to keep the timeline scannable.
 */
fun groupConsecutiveReadOnlySteps(steps: List<AgentStepItem>, isArabic: Boolean = false): List<AgentStepItem> {
    if (steps.size < 2) return steps
    val result = mutableListOf<AgentStepItem>()
    val bucket = mutableListOf<AgentStepItem>()

    fun flushBucket() {
        if (bucket.isEmpty()) return
        if (bucket.size == 1) {
            result.add(bucket.first())
        } else {
            val first = bucket.first()
            val allDone = bucket.none { it.isRunning }
            val allOk = bucket.all { it.success }
            val totalMs = bucket.sumOf { it.durationMs }
            val count = bucket.size
            val label = if (isArabic) "قراءة/بحث ($count خطوات)" else "Read $count files/lookups"
            result.add(
                AgentStepItem(
                    id = "group_${first.id}_$count",
                    step = first.step,
                    kind = StepKind.READ_GROUP,
                    title = label,
                    durationMs = totalMs,
                    success = allOk,
                    isRunning = !allDone,
                    groupedChildren = bucket.toList()
                )
            )
        }
        bucket.clear()
    }

    for (item in steps) {
        val isReadOnlyTool = item.kind == StepKind.TOOL && ToolCapabilityClassifier.isReadOnly(item.title)
        if (isReadOnlyTool) {
            bucket.add(item)
        } else {
            flushBucket()
            result.add(item)
        }
    }
    flushBucket()
    return result
}

@Composable
fun StepCard(
    item: AgentStepItem,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false,
    initiallyExpanded: Boolean = false,
    onOpenInTerminal: ((String) -> Unit)? = null,
    onLoadOffloaded: ((String) -> String?)? = null
) {
    when (item.kind) {
        StepKind.THOUGHT -> ThoughtStepCard(item, modifier, initiallyExpanded)
        StepKind.READ_GROUP -> ReadGroupStepCard(item, modifier, isArabic, onOpenInTerminal, onLoadOffloaded)
        StepKind.TOOL -> ToolStepCard(item, modifier, isArabic, initiallyExpanded, onOpenInTerminal, onLoadOffloaded)
    }
}

@Composable
private fun ThoughtStepCard(
    item: AgentStepItem,
    modifier: Modifier = Modifier,
    initiallyExpanded: Boolean = false
) {
    var expanded by remember(item.id) { mutableStateOf(initiallyExpanded) }
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f),
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clickable { expanded = !expanded }
            .testTag("thought_card_${item.id}")
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Psychology,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = item.title,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = expanded && item.outputPreview.isNotBlank()) {
                Text(
                    text = item.outputPreview,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 6.dp)
                )
            }
        }
    }
}

@Composable
private fun ReadGroupStepCard(
    group: AgentStepItem,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false,
    onOpenInTerminal: ((String) -> Unit)? = null,
    onLoadOffloaded: ((String) -> String?)? = null
) {
    var expanded by remember(group.id) { mutableStateOf(false) }
    val semantic = LocalSemanticColors.current
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .fillMaxWidth()
            .testTag("step_group_${group.id}")
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.FolderOpen,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = group.title,
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (group.durationMs > 0L) {
                    Text(
                        text = formatStepDuration(group.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Icon(
                    imageVector = if (group.success) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                    contentDescription = if (group.success) "OK" else "Failed",
                    tint = if (group.success) semantic.healthy else semantic.danger,
                    modifier = Modifier.size(16.dp)
                )
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(start = 12.dp, end = 12.dp, bottom = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    group.groupedChildren.forEach { child ->
                        ToolStepCard(
                            item = child,
                            isArabic = isArabic,
                            onOpenInTerminal = onOpenInTerminal,
                            onLoadOffloaded = onLoadOffloaded
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ToolStepCard(
    item: AgentStepItem,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false,
    initiallyExpanded: Boolean = false,
    onOpenInTerminal: ((String) -> Unit)? = null,
    onLoadOffloaded: ((String) -> String?)? = null
) {
    var expanded by remember(item.id) { mutableStateOf(initiallyExpanded) }
    var showDiff by remember(item.id) { mutableStateOf(false) }
    var showMore by remember(item.id) { mutableStateOf(false) }
    var offloadedContent by remember(item.id) { mutableStateOf<String?>(null) }
    val clipboard = LocalClipboardManager.current
    val semantic = LocalSemanticColors.current

    val shortArgs = remember(item.argumentsJson) {
        item.argumentsJson.replace('\n', ' ').trim().take(48)
    }

    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .fillMaxWidth()
            .testTag("step_card_${item.id}")
    ) {
        Column {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable { expanded = !expanded }
                    .padding(horizontal = 10.dp, vertical = 10.dp)
                    .testTag("step_card_header_${item.id}"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (item.isRunning) {
                    CircularProgressIndicator(strokeWidth = 2.dp, modifier = Modifier.size(16.dp))
                } else {
                    Icon(
                        imageVector = if (item.title.startsWith("shell") || item.title.startsWith("termux")) {
                            Icons.Outlined.Terminal
                        } else {
                            Icons.Outlined.Build
                        },
                        contentDescription = null,
                        tint = if (item.success) MaterialTheme.colorScheme.primary else semantic.danger,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Text(
                    text = item.title,
                    fontFamily = FontFamily.Monospace,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (shortArgs.isNotBlank()) {
                    Text(
                        text = shortArgs,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f)
                    )
                } else {
                    Spacer(modifier = Modifier.weight(1f))
                }
                if (item.exitCode != null) {
                    Text(
                        text = "exit ${item.exitCode}",
                        style = MaterialTheme.typography.labelSmall,
                        color = if (item.exitCode == 0) semantic.healthy else semantic.danger
                    )
                }
                if (item.durationMs > 0L) {
                    Text(
                        text = formatStepDuration(item.durationMs),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                if (!item.isRunning) {
                    Icon(
                        imageVector = if (item.success) Icons.Outlined.CheckCircle else Icons.Outlined.ErrorOutline,
                        contentDescription = if (item.success) "Success" else "Failed",
                        tint = if (item.success) semantic.healthy else semantic.danger,
                        modifier = Modifier.size(16.dp)
                    )
                }
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = if (expanded) "Collapse" else "Expand",
                    modifier = Modifier.size(18.dp)
                )
            }

            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = 10.dp, end = 10.dp, bottom = 10.dp)
                        .testTag("step_card_body_${item.id}"),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    if (item.argumentsJson.isNotBlank()) {
                        Text(
                            text = if (isArabic) "المعاملات:" else "Arguments:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        LtrCodeBlock(text = item.argumentsJson, maxLinesInline = 20)
                    }

                    val displayedOutput = offloadedContent ?: item.outputPreview
                    if (displayedOutput.isNotBlank()) {
                        val allLines = displayedOutput.split('\n')
                        val lineCap = if (showMore) MAX_INLINE_OUTPUT_LINES else DEFAULT_COLLAPSED_OUTPUT_LINES
                        Text(
                            text = if (isArabic) "المخرجات:" else "Output:",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        if (showDiff && !item.unifiedDiff.isNullOrBlank()) {
                            DiffViewer(unifiedDiff = item.unifiedDiff)
                        } else {
                            LtrCodeBlock(text = displayedOutput, maxLinesInline = lineCap)
                        }
                        if (allLines.size > DEFAULT_COLLAPSED_OUTPUT_LINES || !item.offloadedPath.isNullOrBlank()) {
                            TextButton(
                                onClick = {
                                    if (!showMore && offloadedContent == null && !item.offloadedPath.isNullOrBlank()) {
                                        offloadedContent = onLoadOffloaded?.invoke(item.offloadedPath)
                                    }
                                    showMore = !showMore
                                },
                                modifier = Modifier.testTag("step_show_more_${item.id}")
                            ) {
                                Text(
                                    when {
                                        showMore -> if (isArabic) "عرض أقل" else "Show less"
                                        else -> if (isArabic) "عرض المزيد (${allLines.size} سطر)" else "Show more (${allLines.size} lines)"
                                    }
                                )
                            }
                        }
                    } else if (!item.unifiedDiff.isNullOrBlank()) {
                        DiffViewer(unifiedDiff = item.unifiedDiff)
                    }

                    Row(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        IconButton(
                            onClick = { clipboard.setText(AnnotatedString(item.outputPreview.ifBlank { item.argumentsJson })) },
                            modifier = Modifier.testTag("step_copy_${item.id}")
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.ContentCopy,
                                contentDescription = if (isArabic) "نسخ" else "Copy",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        if (!item.unifiedDiff.isNullOrBlank()) {
                            OutlinedButton(
                                onClick = { showDiff = !showDiff },
                                modifier = Modifier.testTag("step_diff_toggle_${item.id}")
                            ) {
                                Icon(Icons.Outlined.Difference, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (isArabic) "الفرق" else "Diff")
                            }
                        }
                        if (onOpenInTerminal != null && (item.title.startsWith("shell") || item.title.startsWith("termux") || item.title == "code.run")) {
                            OutlinedButton(
                                onClick = { onOpenInTerminal(item.argumentsJson) },
                                modifier = Modifier.testTag("step_open_terminal_${item.id}")
                            ) {
                                Icon(Icons.Outlined.Terminal, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(if (isArabic) "فتح في الطرفية" else "Open in Terminal")
                            }
                        }
                    }
                    Spacer(modifier = Modifier.height(2.dp))
                }
            }
        }
    }
}

private fun formatStepDuration(ms: Long): String =
    if (ms < 1000L) "${ms}ms" else String.format("%.1fs", ms / 1000.0)
