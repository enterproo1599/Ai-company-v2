package com.example.ui.screens

import android.content.Context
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
import androidx.compose.material.icons.outlined.Archive
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.FileRecordEntity
import com.example.data.room.entity.ProjectEntity
import com.example.data.room.entity.ReviewEntity
import com.example.domain.models.ProjectStatus
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun DeliveryScreen(
    strings: AppStrings,
    project: ProjectEntity?,
    reviews: List<ReviewEntity>,
    files: List<FileRecordEntity>,
    employeesById: Map<String, EmployeeEntity>,
    execSummaryText: String?,
    onLoadExecSummary: (String) -> Unit,
    onRunFinalQa: (String) -> Unit,
    onDecideSignOff: (String, Boolean, String?) -> Unit,
    onArchiveProject: (String) -> Unit,
    onShareFile: (Context, FileRecordEntity) -> Unit,
    onBack: () -> Unit
) {
    val semantic = LocalSemanticColors.current
    val context = LocalContext.current
    var showRevisionDialog by remember { mutableStateOf(false) }
    var revisionNote by remember { mutableStateOf("") }

    LaunchedEffect(project?.id, project?.status, files.size) {
        if (project != null) {
            onLoadExecSummary(project.id)
        }
    }

    val latestFiles = remember(files) {
        files.groupBy { it.path }.values.mapNotNull { vers -> vers.maxByOrNull { it.version } }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(project?.title ?: strings.deliveryTitle) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("delivery_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = strings.closeBtn)
                    }
                }
            )
        },
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_delivery")
    ) { padding ->
        if (project == null) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding)
                    .padding(24.dp),
                verticalArrangement = Arrangement.Center,
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Text(strings.projectsEmptyTitle, style = MaterialTheme.typography.titleMedium)
            }
            return@Scaffold
        }

        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(16.dp)
                .testTag("delivery_list"),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(project.title, style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                            Surface(
                                color = when (project.status) {
                                    ProjectStatus.DELIVERED, ProjectStatus.ARCHIVED -> semantic.healthy
                                    ProjectStatus.AWAITING_SIGNOFF -> MaterialTheme.colorScheme.primary
                                    ProjectStatus.FAILED, ProjectStatus.FAILED_WITH_REPORT -> semantic.danger
                                    else -> semantic.warning
                                },
                                shape = MaterialTheme.shapes.small
                            ) {
                                Text(
                                    text = project.status.name,
                                    style = MaterialTheme.typography.labelSmall,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                        }
                        Text(
                            text = when (project.status) {
                                ProjectStatus.AWAITING_SIGNOFF -> strings.awaitingSignOffBanner
                                ProjectStatus.DELIVERED, ProjectStatus.ARCHIVED -> strings.deliveredBanner
                                ProjectStatus.FAILED_WITH_REPORT -> "Execution stopped with a failure report (FAILURE_REPORT.md). Review blockers or open files below."
                                else -> project.request
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            if (project.status == ProjectStatus.EXECUTING) {
                                Button(
                                    onClick = { onRunFinalQa(project.id) },
                                    modifier = Modifier.testTag("delivery_run_qa_btn")
                                ) {
                                    Icon(Icons.Outlined.Verified, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(strings.runFinalQaBtn)
                                }
                            }
                            if (project.status == ProjectStatus.AWAITING_SIGNOFF || project.status == ProjectStatus.FINAL_REVIEW) {
                                Button(
                                    onClick = { onDecideSignOff(project.id, true, null) },
                                    modifier = Modifier.testTag("delivery_approve_signoff_btn")
                                ) {
                                    Icon(Icons.Outlined.CheckCircle, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(strings.signOffApproveBtn)
                                }
                                OutlinedButton(
                                    onClick = { showRevisionDialog = true },
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = semantic.danger),
                                    modifier = Modifier.testTag("delivery_reject_signoff_btn")
                                ) {
                                    Text(strings.signOffRejectBtn)
                                }
                            }
                            if (project.status == ProjectStatus.DELIVERED) {
                                OutlinedButton(
                                    onClick = { onArchiveProject(project.id) },
                                    modifier = Modifier.testTag("delivery_archive_btn")
                                ) {
                                    Icon(Icons.Outlined.Archive, null, Modifier.size(18.dp))
                                    Spacer(Modifier.width(6.dp))
                                    Text(strings.archiveProjectBtn)
                                }
                            }
                        }
                    }
                }
            }

            // Executive Summary Card
            item {
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("delivery_exec_summary_card")
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(strings.execSummaryTitle, style = MaterialTheme.typography.titleSmall)
                        Text(
                            text = execSummaryText?.takeIf { it.isNotBlank() } ?: project.request,
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            // Verified Deliverables
            item {
                Text(
                    text = "${strings.verifiedDeliverablesTitle} (${latestFiles.size})",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            if (latestFiles.isEmpty()) {
                item {
                    Text(
                        text = strings.filesEmptySubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            } else {
                itemsIndexed(latestFiles, key = { _, f -> f.id }) { idx, fileRec ->
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("delivery_file_card_$idx")
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(12.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(Icons.Outlined.Description, null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(10.dp))
                                Column {
                                    Text(fileRec.path, style = MaterialTheme.typography.labelLarge)
                                    Text(
                                        text = "v${fileRec.version} • ${fileRec.mime}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            IconButton(
                                onClick = { onShareFile(context, fileRec) },
                                modifier = Modifier.testTag("delivery_share_file_$idx")
                            ) {
                                Icon(Icons.Outlined.Share, contentDescription = "Share ${fileRec.path}")
                            }
                        }
                    }
                }
            }

            // Quality & Risk Review Trail
            item {
                Text(
                    text = "${strings.finalQaReviewsTitle} (${reviews.size})",
                    style = MaterialTheme.typography.titleSmall
                )
            }
            itemsIndexed(reviews, key = { _, r -> r.id }) { idx, rev ->
                val reviewerName = rev.reviewerId?.let { employeesById[it]?.name ?: it } ?: "QA"
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("delivery_review_card_$idx")
                ) {
                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text("${rev.tier.name} • $reviewerName", style = MaterialTheme.typography.labelLarge)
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

            item { Spacer(Modifier.height(20.dp)) }
        }
    }

    if (showRevisionDialog && project != null) {
        AlertDialog(
            onDismissRequest = { showRevisionDialog = false },
            title = { Text(strings.signOffRejectBtn) },
            text = {
                OutlinedTextField(
                    value = revisionNote,
                    onValueChange = { revisionNote = it },
                    label = { Text(strings.planRejectReasonHint) },
                    modifier = Modifier.fillMaxWidth()
                )
            },
            confirmButton = {
                Button(onClick = {
                    onDecideSignOff(project.id, false, revisionNote.trim().ifEmpty { null })
                    revisionNote = ""
                    showRevisionDialog = false
                }) {
                    Text(strings.signOffRejectBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showRevisionDialog = false }) {
                    Text(strings.cancelBtn)
                }
            }
        )
    }
}
