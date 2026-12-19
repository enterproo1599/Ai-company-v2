package com.example.ui.components.agent

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckBox
import androidx.compose.material.icons.outlined.CheckBoxOutlineBlank
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.HelpOutline
import androidx.compose.material.icons.outlined.Pending
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.TaskAlt
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.AgentTodoEntity
import com.example.domain.engine.PlanArtifact
import com.example.ui.theme.LocalSemanticColors
import java.util.Locale

sealed interface ApprovalDecision {
    data object ApproveOnce : ApprovalDecision
    data object ApproveThisRun : ApprovalDecision
    data object ApproveAlwaysPattern : ApprovalDecision
    data class Deny(val reason: String) : ApprovalDecision
}

/**
 * Live collapsible checklist pinned under the Agent Cockpit header (Phase H2).
 */
@Composable
fun TodoPanel(
    todos: List<AgentTodoEntity>,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false
) {
    if (todos.isEmpty()) return
    var expanded by remember { mutableStateOf(true) }
    val doneCount = todos.count { it.status.equals("done", ignoreCase = true) }
    val semantic = LocalSemanticColors.current

    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .fillMaxWidth()
            .testTag("todo_panel")
    ) {
        Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .minimumInteractiveComponentSize()
                    .clickable { expanded = !expanded }
                    .testTag("todo_panel_toggle"),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.TaskAlt,
                    contentDescription = null,
                    tint = if (doneCount == todos.size) semantic.healthy else MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(18.dp)
                )
                Text(
                    text = if (isArabic) "المهام ($doneCount/${todos.size})" else "Todos ($doneCount/${todos.size})",
                    style = MaterialTheme.typography.labelLarge,
                    modifier = Modifier.weight(1f)
                )
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                    modifier = Modifier.size(18.dp)
                )
            }
            AnimatedVisibility(visible = expanded) {
                Column(
                    modifier = Modifier.padding(bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    todos.sortedBy { it.sortOrder }.forEach { todo ->
                        val icon = when (todo.status.lowercase(Locale.ROOT)) {
                            "done" -> Icons.Outlined.CheckBox
                            "in_progress" -> Icons.Outlined.Pending
                            "cancelled" -> Icons.Outlined.Close
                            else -> Icons.Outlined.CheckBoxOutlineBlank
                        }
                        val tint = when (todo.status.lowercase(Locale.ROOT)) {
                            "done" -> semantic.healthy
                            "in_progress" -> semantic.warning
                            "cancelled" -> MaterialTheme.colorScheme.onSurfaceVariant
                            else -> MaterialTheme.colorScheme.onSurfaceVariant
                        }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Icon(icon, contentDescription = todo.status, tint = tint, modifier = Modifier.size(16.dp))
                            Text(
                                text = todo.text,
                                style = MaterialTheme.typography.bodySmall,
                                color = if (todo.status == "cancelled") MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
                                maxLines = 2,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * Inline approval card replacing scattered dialogs (Phase H2).
 * Supports 4 distinct outcomes wired to HookEngine: Once / This run / Always / Deny with reason.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ApprovalSheet(
    toolName: String,
    tier: Int,
    reason: String,
    preview: String,
    modifier: Modifier = Modifier,
    workingDir: String? = null,
    isArabic: Boolean = false,
    onDecision: (ApprovalDecision) -> Unit
) {
    val semantic = LocalSemanticColors.current
    val tierColor = when {
        tier >= 3 -> semantic.danger
        tier == 2 -> semantic.warning
        else -> MaterialTheme.colorScheme.primary
    }
    var showDenyReason by remember { mutableStateOf(false) }
    var denyReason by remember { mutableStateOf("") }

    Card(
        colors = CardDefaults.cardColors(containerColor = tierColor.copy(alpha = 0.08f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("approval_sheet")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.Security, contentDescription = null, tint = tierColor, modifier = Modifier.size(20.dp))
                Text(
                    text = if (isArabic) "موافقة · المستوى $tier · $toolName" else "Approval · tier $tier · $toolName",
                    style = MaterialTheme.typography.titleSmall,
                    color = tierColor
                )
            }
            Text(text = reason, style = MaterialTheme.typography.bodySmall)
            if (!workingDir.isNullOrBlank()) {
                Text(
                    text = "cwd: $workingDir",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (preview.isNotBlank()) {
                if (preview.contains("@@") || preview.startsWith("--- ")) {
                    DiffViewer(unifiedDiff = preview, maxLinesInline = 30)
                } else {
                    LtrCodeBlock(text = preview, maxLinesInline = 20)
                }
            }
            AnimatedVisibility(visible = showDenyReason) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = denyReason,
                        onValueChange = { denyReason = it },
                        label = { Text(if (isArabic) "سبب الرفض (يُرسل للوكيل)" else "Reason for denial (sent to agent)") },
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("approval_deny_reason_input")
                    )
                    Button(
                        onClick = {
                            onDecision(ApprovalDecision.Deny(denyReason.trim().ifBlank { "Denied by Chairman" }))
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = semantic.danger),
                        modifier = Modifier.testTag("approval_confirm_deny_btn")
                    ) {
                        Text(if (isArabic) "تأكيد الرفض" else "Confirm Deny")
                    }
                }
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = { onDecision(ApprovalDecision.ApproveOnce) },
                    modifier = Modifier.testTag("approval_once_btn")
                ) {
                    Text(if (isArabic) "مرة واحدة" else "Once")
                }
                OutlinedButton(
                    onClick = { onDecision(ApprovalDecision.ApproveThisRun) },
                    modifier = Modifier.testTag("approval_this_run_btn")
                ) {
                    Text(if (isArabic) "لهذا التشغيل" else "This run")
                }
                OutlinedButton(
                    onClick = { onDecision(ApprovalDecision.ApproveAlwaysPattern) },
                    modifier = Modifier.testTag("approval_always_btn")
                ) {
                    Text(if (isArabic) "دائماً" else "Always")
                }
                TextButton(
                    onClick = { showDenyReason = !showDenyReason },
                    modifier = Modifier.testTag("approval_deny_btn")
                ) {
                    Text(
                        text = if (isArabic) "رفض…" else "Deny…",
                        color = semantic.danger
                    )
                }
            }
        }
    }
}

/**
 * Editable Plan Mode preview card (Phase H2 / G3).
 */
@Composable
fun PlanCard(
    plan: PlanArtifact,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false,
    onApprove: (PlanArtifact) -> Unit,
    onDismiss: () -> Unit
) {
    var editing by remember(plan.planId) { mutableStateOf(false) }
    var editedStepsText by remember(plan.planId) { mutableStateOf(plan.steps.joinToString("\n")) }

    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("plan_card")
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (isArabic) "خطة مقترحة: ${plan.title}" else "Proposed Plan: ${plan.title}",
                style = MaterialTheme.typography.titleSmall
            )
            Text(
                text = if (isArabic) {
                    "تقدير: ${plan.estimatedSteps} خطوات · ~$${String.format(Locale.US, "%.2f", plan.estimatedCostUsd)}"
                } else {
                    "Est. ${plan.estimatedSteps} steps · ~$${String.format(Locale.US, "%.2f", plan.estimatedCostUsd)}"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (editing) {
                OutlinedTextField(
                    value = editedStepsText,
                    onValueChange = { editedStepsText = it },
                    label = { Text(if (isArabic) "الخطوات (سطر لكل خطوة)" else "Steps (one per line)") },
                    minLines = 3,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("plan_edit_input")
                )
            } else {
                plan.steps.forEachIndexed { idx, step ->
                    Text(
                        text = "${idx + 1}. $step",
                        style = MaterialTheme.typography.bodySmall
                    )
                }
            }
            if (plan.filesLikelyTouched.isNotEmpty()) {
                Text(
                    text = (if (isArabic) "الملفات المتوقعة: " else "Files: ") + plan.filesLikelyTouched.joinToString(", "),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        val updatedSteps = editedStepsText.lines().map { it.trim() }.filter { it.isNotEmpty() }
                            .ifEmpty { plan.steps }
                        onApprove(plan.copy(steps = updatedSteps))
                    },
                    modifier = Modifier.testTag("plan_approve_btn")
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isArabic) "اعتماد وتنفيذ" else "Approve & Run")
                }
                OutlinedButton(
                    onClick = { editing = !editing },
                    modifier = Modifier.testTag("plan_edit_btn")
                ) {
                    Text(if (editing) (if (isArabic) "معاينة" else "Preview") else (if (isArabic) "تعديل" else "Edit"))
                }
                TextButton(
                    onClick = onDismiss,
                    modifier = Modifier.testTag("plan_dismiss_btn")
                ) {
                    Text(if (isArabic) "إلغاء" else "Cancel")
                }
            }
        }
    }
}

/**
 * Single blocking clarification question card (Phase H2 / G4).
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ClarifyCard(
    question: String,
    options: List<String>,
    defaultOption: String,
    patienceSeconds: Int,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false,
    onSelectOption: (String) -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.55f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("clarify_card")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.HelpOutline, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = if (isArabic) "استيضاح ($patienceSeconds ث)" else "Clarification (${patienceSeconds}s)",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            Text(text = question, style = MaterialTheme.typography.bodyMedium)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                options.forEach { opt ->
                    val isDefault = opt == defaultOption
                    AssistChip(
                        onClick = { onSelectOption(opt) },
                        label = {
                            Text(if (isDefault) "$opt ★" else opt)
                        },
                        modifier = Modifier.testTag("clarify_opt_${opt.lowercase(Locale.ROOT).replace(' ', '_')}")
                    )
                }
            }
        }
    }
}

@Composable
fun RuntimeOfflineCard(
    reason: String,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false,
    onRetry: () -> Unit,
    onOpenWizard: () -> Unit,
    onContinueWithoutRuntime: () -> Unit
) {
    val semantic = LocalSemanticColors.current
    Card(
        colors = CardDefaults.cardColors(containerColor = semantic.warning.copy(alpha = 0.14f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("runtime_offline_card")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Icon(Icons.Outlined.WarningAmber, contentDescription = null, tint = semantic.warning)
                Text(
                    text = if (isArabic) "بيئة التنفيذ غير متصلة" else "Execution runtime offline",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            Text(text = reason, style = MaterialTheme.typography.bodySmall)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onRetry, modifier = Modifier.testTag("runtime_retry_btn")) {
                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(modifier = Modifier.width(4.dp))
                    Text(if (isArabic) "إعادة المحاولة" else "Retry")
                }
                OutlinedButton(onClick = onOpenWizard, modifier = Modifier.testTag("runtime_fix_btn")) {
                    Text(if (isArabic) "إصلاح" else "Fix")
                }
                TextButton(onClick = onContinueWithoutRuntime, modifier = Modifier.testTag("runtime_skip_btn")) {
                    Text(if (isArabic) "متابعة بدون" else "Skip")
                }
            }
        }
    }
}

@Composable
fun ResumeCard(
    reason: String,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false,
    onResume: () -> Unit,
    onDismiss: () -> Unit
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.5f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("resume_card")
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = if (isArabic) "تشغيل متوقف عند نقطة حفظ" else "Run paused at checkpoint",
                style = MaterialTheme.typography.titleSmall
            )
            Text(text = reason, style = MaterialTheme.typography.bodySmall)
            Spacer(modifier = Modifier.height(2.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onResume, modifier = Modifier.testTag("resume_run_btn")) {
                    Text(if (isArabic) "استئناف" else "Resume")
                }
                TextButton(onClick = onDismiss, modifier = Modifier.testTag("dismiss_resume_btn")) {
                    Text(if (isArabic) "تجاهل" else "Dismiss")
                }
            }
        }
    }
}
