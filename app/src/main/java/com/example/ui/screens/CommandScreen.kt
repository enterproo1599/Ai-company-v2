package com.example.ui.screens

import android.content.Intent
import android.speech.RecognizerIntent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.models.AppLanguage
import com.example.domain.models.ProjectStatus
import com.example.ui.components.ScreenUiState
import com.example.ui.components.StateScaffold
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.flow.Flow

import android.provider.OpenableColumns
import androidx.compose.ui.platform.LocalContext
import com.example.domain.repository.PendingAttachment

import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material3.OutlinedButton

@Composable
fun CommandScreen(
    strings: AppStrings,
    language: AppLanguage,
    state: ScreenUiState<CommandContentData>,
    events: Flow<String>,
    onRetry: () -> Unit,
    onSubmitRequest: (String, AppLanguage, List<PendingAttachment>, String, String) -> Unit,
    onAnswerClarification: (Int, String) -> Unit,
    onSubmitClarifications: (String) -> Unit,
    onRunRouting: (String) -> Unit,
    onSelectProject: (String) -> Unit,
    onOpenApprovals: (String) -> Unit = {},
    onRunDemoProject: (AppLanguage) -> Unit = {}
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(events) {
        events.collect { msg -> snackbarHostState.showSnackbar(msg) }
    }

    val context = LocalContext.current
    var requestInput by rememberSaveable { mutableStateOf("") }
    var selectedPriority by rememberSaveable { mutableStateOf("NORMAL") }
    var deadlineInput by rememberSaveable { mutableStateOf("") }
    var attachedFileName by rememberSaveable { mutableStateOf<String?>(null) }
    var pendingAttachment by remember { mutableStateOf<PendingAttachment?>(null) }

    val speechLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        if (result.resultCode == android.app.Activity.RESULT_OK) {
            val spokenText = result.data?.getStringArrayListExtra(RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()
            if (!spokenText.isNullOrBlank()) {
                requestInput = if (requestInput.isBlank()) spokenText else "$requestInput $spokenText"
            }
        }
    }

    val filePickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            var resolvedName = uri.lastPathSegment ?: "Attached File"
            var sizeBytes = 0L
            runCatching {
                context.contentResolver.query(uri, null, null, null, null)?.use { cursor ->
                    if (cursor.moveToFirst()) {
                        val nameIdx = cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                        val sizeIdx = cursor.getColumnIndex(OpenableColumns.SIZE)
                        if (nameIdx >= 0) resolvedName = cursor.getString(nameIdx) ?: resolvedName
                        if (sizeIdx >= 0) sizeBytes = cursor.getLong(sizeIdx)
                    }
                }
            }
            val mime = context.contentResolver.getType(uri) ?: "application/octet-stream"
            attachedFileName = resolvedName
            pendingAttachment = PendingAttachment(uri = uri.toString(), mime = mime, sizeBytes = sizeBytes)
        }
    }

    StateScaffold(
        state = state,
        emptyIcon = Icons.Outlined.AttachFile,
        loadingLabel = strings.loadingLabel,
        errorTitle = strings.errorDefaultTitle,
        retryLabel = strings.retryLabel,
        onRetry = onRetry,
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_command")
    ) { data ->
        val semantic = LocalSemanticColors.current
        val activeProj = data.activeProject
        val activeBrief = data.activeBrief

        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(text = strings.commandEmptyTitle, style = MaterialTheme.typography.headlineSmall)
                Text(
                    text = strings.commandEmptySubtitle,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                OutlinedButton(
                    onClick = { onRunDemoProject(language) },
                    enabled = !data.isProcessing,
                    modifier = Modifier.testTag("run_demo_project_btn")
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(strings.runDemoProjectBtn)
                }

                if (data.pendingApprovals.isNotEmpty()) {
                    val latestApproval = data.pendingApprovals.first()
                    Card(
                        colors = CardDefaults.cardColors(containerColor = semantic.warning.copy(alpha = 0.14f)),
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("command_approvals_banner")
                    ) {
                        Column(
                            modifier = Modifier.padding(12.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "${strings.commandApprovalsBannerTitle} (${data.pendingApprovals.size})",
                                style = MaterialTheme.typography.titleSmall,
                                color = semantic.warning
                            )
                            Text(
                                text = "${latestApproval.kind.name}: ${latestApproval.note ?: latestApproval.refId}",
                                style = MaterialTheme.typography.bodySmall
                            )
                            Button(
                                onClick = { onOpenApprovals(latestApproval.projectId) },
                                modifier = Modifier.testTag("command_open_approvals_btn")
                            ) {
                                Text(strings.commandReviewInProjectsBtn)
                            }
                        }
                    }
                }

                if (data.projects.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        data.projects.forEach { proj ->
                            FilterChip(
                                selected = proj.id == activeProj?.id,
                                onClick = { onSelectProject(proj.id) },
                                label = { Text(proj.title) },
                                modifier = Modifier.testTag("command_project_chip_${proj.id}")
                            )
                        }
                    }
                }

                // Request Submission Card
                Card(
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        OutlinedTextField(
                            value = requestInput,
                            onValueChange = { requestInput = it },
                            label = { Text(strings.playgroundInputHint) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("command_input_field"),
                            minLines = 3,
                            maxLines = 6
                        )

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${strings.commandPriorityLabel}:",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            listOf("NORMAL", "HIGH", "URGENT").forEach { priority ->
                                FilterChip(
                                    selected = selectedPriority == priority,
                                    onClick = { selectedPriority = priority },
                                    label = { Text(priority) },
                                    modifier = Modifier.testTag("priority_chip_$priority")
                                )
                            }
                        }

                        OutlinedTextField(
                            value = deadlineInput,
                            onValueChange = { deadlineInput = it },
                            label = { Text(strings.commandDeadlineHint) },
                            singleLine = true,
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("command_deadline_input")
                        )

                        if (attachedFileName != null) {
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = MaterialTheme.shapes.small
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(Icons.Outlined.AttachFile, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(text = attachedFileName!!, style = MaterialTheme.typography.labelMedium)
                                }
                            }
                        }

                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                IconButton(
                                    onClick = {
                                        val intent = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                                            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                                            putExtra(RecognizerIntent.EXTRA_LANGUAGE, if (language == AppLanguage.AR) "ar-EG" else "en-US")
                                        }
                                        runCatching { speechLauncher.launch(intent) }
                                    },
                                    modifier = Modifier.testTag("voice_input_btn")
                                ) {
                                    Icon(
                                        Icons.Outlined.Mic,
                                        contentDescription = strings.commandVoiceDesc,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                                IconButton(
                                    onClick = { filePickerLauncher.launch(arrayOf("*/*")) },
                                    modifier = Modifier.testTag("file_attach_btn")
                                ) {
                                    Icon(
                                        Icons.Outlined.AttachFile,
                                        contentDescription = strings.commandAttachDesc,
                                        tint = MaterialTheme.colorScheme.primary
                                    )
                                }
                            }

                            Button(
                                onClick = {
                                    if (requestInput.isNotBlank()) {
                                        val combined = if (attachedFileName != null) {
                                            "$requestInput\n[Attachment: $attachedFileName]"
                                        } else {
                                            requestInput
                                        }
                                        val atts = listOfNotNull(pendingAttachment)
                                        onSubmitRequest(combined, language, atts, selectedPriority, deadlineInput)
                                        requestInput = ""
                                        selectedPriority = "NORMAL"
                                        deadlineInput = ""
                                        attachedFileName = null
                                        pendingAttachment = null
                                    }
                                },
                                enabled = !data.isProcessing && requestInput.isNotBlank(),
                                modifier = Modifier.testTag("submit_command_btn")
                            ) {
                                if (data.isProcessing) {
                                    CircularProgressIndicator(modifier = Modifier.size(18.dp), color = MaterialTheme.colorScheme.onPrimary)
                                } else {
                                    Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = null, modifier = Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(strings.playgroundSendBtn)
                                }
                            }
                        }
                    }
                }

                // Active Project / CEO Intake Status Card
                if (activeProj != null) {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(text = activeProj.title, style = MaterialTheme.typography.titleMedium)
                                Surface(
                                    color = when (activeProj.status) {
                                        ProjectStatus.FAILED, ProjectStatus.FAILED_WITH_REPORT -> semantic.danger
                                        ProjectStatus.CLARIFYING, ProjectStatus.AWAITING_APPROVAL, ProjectStatus.PAUSED -> semantic.warning
                                        else -> semantic.healthy
                                    },
                                    shape = MaterialTheme.shapes.small
                                ) {
                                    Text(
                                        text = activeProj.status.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                    )
                                }
                            }

                            if (activeBrief != null) {
                                Text(
                                    text = "${strings.commandObjectiveLabel}: ${activeBrief.objective}",
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (activeBrief.deliverables.isNotEmpty()) {
                                    Text(
                                        text = "${strings.commandDeliverablesLabel}: ${activeBrief.deliverables.joinToString(", ")}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            if (data.pendingQuestions.isNotEmpty()) {
                                Text(
                                    text = strings.commandClarifyingTitle,
                                    style = MaterialTheme.typography.titleSmall,
                                    color = semantic.warning
                                )
                                data.pendingQuestions.forEach { q ->
                                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                        Text(text = "Q${q.questionNumber}: ${q.question}", style = MaterialTheme.typography.bodyMedium)
                                        OutlinedTextField(
                                            value = data.currentClarificationAnswers[q.questionNumber] ?: "",
                                            onValueChange = { onAnswerClarification(q.questionNumber, it) },
                                            label = { Text(strings.commandAnswerHint) },
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .testTag("clarify_input_${q.questionNumber}")
                                        )
                                    }
                                }
                                Button(
                                    onClick = { onSubmitClarifications(activeProj.id) },
                                    enabled = !data.isProcessing,
                                    modifier = Modifier.testTag("submit_clarifications_btn")
                                ) {
                                    Text(strings.commandSubmitAnswersBtn)
                                }
                            } else if (activeProj.status == ProjectStatus.ROUTING || activeProj.status == ProjectStatus.DRAFT) {
                                Button(
                                    onClick = { onRunRouting(activeProj.id) },
                                    enabled = !data.isProcessing,
                                    modifier = Modifier.testTag("run_coo_routing_btn")
                                ) {
                                    Text(strings.commandRunRoutingBtn)
                                }
                            }
                        }
                    }
                }

                Spacer(modifier = Modifier.height(20.dp))
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }
}
