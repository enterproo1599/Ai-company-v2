package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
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
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.AttachFile
import androidx.compose.material.icons.outlined.Menu
import androidx.compose.material.icons.outlined.Mic
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material.icons.outlined.SwapHoriz
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DrawerValue
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalDrawerSheet
import androidx.compose.material3.ModalNavigationDrawer
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberDrawerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.EmployeeEntity
import com.example.domain.engine.PlanArtifact
import com.example.domain.models.AppLanguage
import com.example.ui.components.agent.ActiveRunSummary
import com.example.ui.components.agent.AgentStepItem
import com.example.ui.components.agent.ApprovalDecision
import com.example.ui.components.agent.ApprovalSheet
import com.example.ui.components.agent.ClarifyCard
import com.example.ui.components.agent.CockpitOnboardingCard
import com.example.ui.components.agent.ContextMeter
import com.example.ui.components.agent.CostChip
import com.example.ui.components.agent.MentionItem
import com.example.ui.components.agent.MentionPicker
import com.example.ui.components.agent.PlanCard
import com.example.ui.components.agent.ResumeCard
import com.example.ui.components.agent.RunTray
import com.example.ui.components.agent.RuntimeOfflineCard
import com.example.ui.components.agent.SlashPalette
import com.example.ui.components.agent.StepCard
import com.example.ui.components.agent.StepKind
import com.example.ui.components.agent.TodoPanel
import com.example.ui.components.agent.UsageDetailSheet
import com.example.ui.components.agent.groupConsecutiveReadOnlySteps
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.launch

/**
 * Primary chat-first Agent Cockpit home screen (Phase H1/H2/H3).
 * Features:
 * - Left session drawer (search, pin, per-employee filter)
 * - Header: employee chip, Solo/Project/Plan mode chips, model chip, engine chip, ContextMeter, CostChip, RunTray
 * - Collapsible live TodoPanel
 * - Grouped StepCards, inline ApprovalSheet, PlanCard, ClarifyCard, RuntimeOfflineCard, ResumeCard
 * - Composer: `/` slash palette, `@` mention picker, attach/mic hooks, Send / Stop / Steer
 */
@Composable
fun AgentCockpitScreen(
    language: AppLanguage,
    dmState: EmployeeDmUiState,
    employees: List<EmployeeEntity>,
    activeModelLabel: String,
    activeEngine: String, // NATIVE | HERMES
    cockpitMode: String, // SOLO | PROJECT | PLAN
    activeRuns: List<ActiveRunSummary>,
    mentionItems: List<MentionItem>,
    onSelectEmployee: (String) -> Unit,
    onSelectMode: (String) -> Unit,
    onToggleEngine: () -> Unit,
    onOpenModelSwitcher: () -> Unit,
    onOpenActivitySheet: () -> Unit,
    onOpenRuntimeSetup: () -> Unit,
    onOpenSettings: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenQualityLab: () -> Unit,
    onOpenProjectCommand: () -> Unit,
    onSendMessage: (String) -> Unit,
    onSteerRun: (String) -> Unit,
    onStopRun: () -> Unit,
    onApprovalDecision: (ApprovalDecision) -> Unit,
    onApprovePlan: (PlanArtifact) -> Unit,
    onDismissPlan: () -> Unit,
    onSelectClarification: (String) -> Unit,
    onResumeCheckpoint: () -> Unit,
    onDismissCheckpoint: () -> Unit,
    onContinueWithoutRuntime: () -> Unit,
    onOpenTerminal: (String) -> Unit = {}
) {
    val isAr = language == AppLanguage.AR
    val semantic = LocalSemanticColors.current
    val drawerState = rememberDrawerState(DrawerValue.Closed)
    val scope = rememberCoroutineScope()

    var composerText by rememberSaveable { mutableStateOf("") }
    var sessionSearch by rememberSaveable { mutableStateOf("") }
    var pinnedIds by remember { mutableStateOf(setOf<String>()) }
    var showUsageSheet by remember { mutableStateOf(false) }
    var onboardingDismissed by rememberSaveable { mutableStateOf(false) }

    val activeEmp = dmState.employee ?: employees.firstOrNull()
    val groupedSteps = remember(dmState.steps, isAr) {
        val mapped = dmState.steps.map { s ->
            AgentStepItem(
                id = s.id,
                step = s.step,
                kind = if (s.kind.equals("THOUGHT", true)) StepKind.THOUGHT else StepKind.TOOL,
                title = s.title,
                argumentsJson = s.argumentsJson,
                outputPreview = s.outputPreview,
                offloadedPath = s.offloadedPath,
                durationMs = s.durationMs,
                success = s.success,
                isRunning = s.isRunning
            )
        }
        groupConsecutiveReadOnlySteps(mapped, isArabic = isAr)
    }

    val runStatusLabel = when {
        dmState.pendingApproval != null -> if (isAr) "بانتظار موافقة" else "Awaiting approval"
        dmState.runtimeOfflineReason != null -> if (isAr) "التشغيل غير متصل" else "Runtime offline"
        dmState.isStreaming -> if (isAr) "يعمل…" else "Running…"
        dmState.planProposal != null -> if (isAr) "بانتظار اعتماد الخطة" else "Plan ready"
        dmState.pendingClarification != null -> if (isAr) "بانتظار إجابة" else "Needs input"
        dmState.pausedCheckpointId != null -> if (isAr) "متوقف مؤقتاً" else "Paused"
        else -> if (isAr) "جاهز" else "Ready"
    }
    val statusColor = when {
        dmState.pendingApproval != null || dmState.runtimeOfflineReason != null -> semantic.warning
        dmState.isStreaming -> MaterialTheme.colorScheme.primary
        dmState.errorMessage != null -> semantic.danger
        else -> semantic.healthy
    }

    ModalNavigationDrawer(
        drawerState = drawerState,
        drawerContent = {
            ModalDrawerSheet(modifier = Modifier.testTag("agent_sessions_drawer")) {
                Column(
                    modifier = Modifier
                        .fillMaxHeight()
                        .padding(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = if (isAr) "الجلسات والمختصون" else "Sessions & Specialists",
                        style = MaterialTheme.typography.titleMedium
                    )
                    OutlinedTextField(
                        value = sessionSearch,
                        onValueChange = { sessionSearch = it },
                        placeholder = { Text(if (isAr) "بحث…" else "Search…") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("drawer_search_input")
                    )
                    val filtered = remember(employees, sessionSearch, pinnedIds) {
                        employees
                            .filter { e ->
                                sessionSearch.isBlank() ||
                                    e.name.contains(sessionSearch, true) ||
                                    e.nameAr.contains(sessionSearch, true) ||
                                    e.title.contains(sessionSearch, true)
                            }
                            .sortedByDescending { it.id in pinnedIds }
                    }
                    LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        items(filtered, key = { it.id }) { emp ->
                            val isSelected = activeEmp?.id == emp.id
                            val isPinned = emp.id in pinnedIds
                            Surface(
                                color = if (isSelected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .minimumInteractiveComponentSize()
                                    .clickable {
                                        onSelectEmployee(emp.id)
                                        scope.launch { drawerState.close() }
                                    }
                                    .testTag("drawer_emp_${emp.id}")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    SpecialistAvatar(name = emp.name, avatarSeed = emp.avatarSeed, status = emp.status, size = 32.dp)
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (isAr) emp.nameAr else emp.name,
                                            style = MaterialTheme.typography.labelLarge,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (isAr) emp.titleAr else emp.title,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = {
                                            pinnedIds = if (isPinned) pinnedIds - emp.id else pinnedIds + emp.id
                                        }
                                    ) {
                                        Icon(
                                            Icons.Outlined.PushPin,
                                            contentDescription = if (isPinned) "Unpin" else "Pin",
                                            tint = if (isPinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                                            modifier = Modifier.size(18.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .testTag("screen_agent_cockpit")
        ) {
            // --- Header Row 1: Drawer, Employee chip, Mode chips ---
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                IconButton(
                    onClick = { scope.launch { drawerState.open() } },
                    modifier = Modifier.testTag("agent_drawer_btn")
                ) {
                    Icon(Icons.Outlined.Menu, contentDescription = if (isAr) "الجلسات" else "Sessions")
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable { scope.launch { drawerState.open() } }
                        .testTag("agent_employee_chip")
                ) {
                    Text(
                        text = activeEmp?.let { if (isAr) it.nameAr else it.name } ?: if (isAr) "الوكيل" else "Agent",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp).widthIn(max = 100.dp)
                    )
                }
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    listOf("SOLO" to (if (isAr) "فردي" else "Solo"), "PROJECT" to (if (isAr) "مشروع" else "Project"), "PLAN" to (if (isAr) "خطة" else "Plan")).forEach { (id, label) ->
                        FilterChip(
                            selected = cockpitMode == id,
                            onClick = { onSelectMode(id) },
                            label = { Text(label, maxLines = 1) },
                            modifier = Modifier.testTag("mode_chip_${id.lowercase()}")
                        )
                    }
                }
                IconButton(onClick = onOpenActivitySheet, modifier = Modifier.testTag("agent_activity_btn")) {
                    Icon(Icons.Outlined.MonitorHeart, contentDescription = if (isAr) "النشاط" else "Activity")
                }
            }

            // --- Header Row 2: Model, Engine, Context ring, Cost, Run tray, Status ---
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState())
                    .padding(horizontal = 12.dp, vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onOpenModelSwitcher)
                        .testTag("agent_model_chip")
                ) {
                    Text(
                        text = activeModelLabel.ifBlank { if (isAr) "اختر نموذج" else "Model" },
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp).widthIn(max = 110.dp)
                    )
                }
                Surface(
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .minimumInteractiveComponentSize()
                        .clickable(onClick = onToggleEngine)
                        .testTag("agent_engine_chip")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
                    ) {
                        Icon(Icons.Outlined.SwapHoriz, contentDescription = null, modifier = Modifier.size(14.dp))
                        Text(activeEngine, style = MaterialTheme.typography.labelSmall)
                    }
                }
                ContextMeter(
                    estimatedTokens = dmState.estimatedContextTokens,
                    contextWindow = dmState.contextWindowTokens,
                    onClick = { showUsageSheet = true }
                )
                CostChip(
                    costUsd = dmState.lastCostUsd,
                    cacheHitPercent = dmState.cacheHitPercent,
                    onClick = { showUsageSheet = true }
                )
                RunTray(activeRuns = activeRuns, isArabic = isAr)
                Surface(
                    color = statusColor.copy(alpha = 0.14f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.testTag("agent_status_badge")
                ) {
                    Text(
                        text = runStatusLabel,
                        style = MaterialTheme.typography.labelSmall,
                        color = statusColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // --- Live collapsible TodoPanel ---
            if (dmState.todos.isNotEmpty()) {
                TodoPanel(
                    todos = dmState.todos,
                    isArabic = isAr,
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)
                )
            }

            // --- Main Transcript / StepCards Stream ---
            LazyColumn(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
                    .testTag("agent_timeline_list"),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (dmState.messages.isEmpty() && dmState.steps.isEmpty() && !onboardingDismissed) {
                    item(key = "onboarding") {
                        CockpitOnboardingCard(
                            hasModel = activeModelLabel.isNotBlank(),
                            isArabic = isAr,
                            onConnectModel = onOpenSettings,
                            onSetupRuntime = onOpenRuntimeSetup,
                            onRunSampleTask = {
                                onSendMessage(
                                    if (isAr) "أنشئ ملف CSV لـ 10 منتجات ثم حوّله إلى تقرير Excel منسق مع المجموع."
                                    else "Create a CSV of 10 products and make an Excel report with totals."
                                )
                            },
                            onDismiss = { onboardingDismissed = true }
                        )
                    }
                }

                items(dmState.messages, key = { it.id }) { msg ->
                    val isUser = msg.authorId == "chairman"
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = if (isUser) Arrangement.End else Arrangement.Start
                    ) {
                        Card(
                            colors = CardDefaults.cardColors(
                                containerColor = if (isUser) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surface
                            ),
                            modifier = Modifier.widthIn(max = 320.dp)
                        ) {
                            Text(
                                text = msg.content,
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (isUser) MaterialTheme.colorScheme.onPrimaryContainer else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                            )
                        }
                    }
                }

                items(groupedSteps, key = { it.id }) { stepItem ->
                    StepCard(
                        item = stepItem,
                        isArabic = isAr,
                        onOpenInTerminal = onOpenTerminal
                    )
                }

                if (dmState.streamingBuffer.isNotBlank()) {
                    item(key = "streaming_buffer") {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = dmState.streamingBuffer,
                                style = MaterialTheme.typography.bodyMedium,
                                modifier = Modifier.padding(12.dp)
                            )
                        }
                    }
                }

                dmState.planProposal?.let { plan ->
                    item(key = "plan_proposal") {
                        PlanCard(
                            plan = plan,
                            isArabic = isAr,
                            onApprove = onApprovePlan,
                            onDismiss = onDismissPlan
                        )
                    }
                }

                dmState.pendingClarification?.let { clarify ->
                    item(key = "clarify_card") {
                        ClarifyCard(
                            question = clarify.question,
                            options = clarify.options,
                            defaultOption = clarify.defaultOption,
                            patienceSeconds = clarify.patienceSeconds,
                            isArabic = isAr,
                            onSelectOption = onSelectClarification
                        )
                    }
                }

                dmState.pendingApproval?.let { approval ->
                    item(key = "approval_sheet") {
                        ApprovalSheet(
                            toolName = approval.tool,
                            tier = if (approval.tool.startsWith("shell") || approval.tool.startsWith("termux")) 2 else 1,
                            reason = approval.reason,
                            preview = approval.preview,
                            isArabic = isAr,
                            onDecision = onApprovalDecision
                        )
                    }
                }

                dmState.runtimeOfflineReason?.let { reason ->
                    item(key = "runtime_offline_card") {
                        RuntimeOfflineCard(
                            reason = reason,
                            isArabic = isAr,
                            onRetry = onResumeCheckpoint,
                            onOpenWizard = onOpenRuntimeSetup,
                            onContinueWithoutRuntime = onContinueWithoutRuntime
                        )
                    }
                }

                if (dmState.pausedCheckpointId != null && dmState.pendingApproval == null &&
                    dmState.planProposal == null && dmState.pendingClarification == null &&
                    dmState.runtimeOfflineReason == null
                ) {
                    item(key = "resume_card") {
                        ResumeCard(
                            reason = dmState.pausedReason ?: (if (isAr) "تم الإيقاف المؤقت" else "Run paused"),
                            isArabic = isAr,
                            onResume = onResumeCheckpoint,
                            onDismiss = onDismissCheckpoint
                        )
                    }
                }

                dmState.errorMessage?.let { err ->
                    item(key = "error_banner") {
                        Surface(
                            color = MaterialTheme.colorScheme.errorContainer,
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = err,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onErrorContainer,
                                modifier = Modifier.padding(10.dp)
                            )
                        }
                    }
                }
            }

            // --- Slash Command Palette & @Mention Picker ---
            val trimmed = composerText.trimStart()
            if (trimmed.startsWith("/") && !trimmed.contains(' ')) {
                SlashPalette(
                    query = trimmed,
                    isArabic = isAr,
                    onSelect = { cmd ->
                        when (cmd) {
                            "/solo" -> { onSelectMode("SOLO"); composerText = "" }
                            "/project" -> { onSelectMode("PROJECT"); composerText = ""; onOpenProjectCommand() }
                            "/plan" -> { onSelectMode("PLAN"); composerText = "" }
                            "/usage" -> { showUsageSheet = true; composerText = "" }
                            "/model" -> { onOpenModelSwitcher(); composerText = "" }
                            "/engine" -> { onToggleEngine(); composerText = "" }
                            "/skills" -> { onOpenSkills(); composerText = "" }
                            "/selftest" -> { onOpenQualityLab(); composerText = "" }
                            else -> composerText = "$cmd "
                        }
                    },
                    modifier = Modifier.padding(horizontal = 12.dp)
                )
            } else {
                val lastWord = composerText.substringAfterLast(' ')
                if (lastWord.startsWith("@")) {
                    MentionPicker(
                        query = lastWord,
                        items = mentionItems,
                        onSelect = { item ->
                            val prefix = composerText.dropLast(lastWord.length)
                            composerText = "$prefix${item.insertText} "
                        },
                        modifier = Modifier.padding(horizontal = 12.dp)
                    )
                }
            }

            // --- Composer Bar ---
            Surface(
                color = MaterialTheme.colorScheme.surface,
                tonalElevation = 3.dp,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = { composerText = "${composerText.trimEnd()} @".trimStart() },
                        modifier = Modifier.testTag("agent_attach_btn")
                    ) {
                        Icon(Icons.Outlined.AttachFile, contentDescription = if (isAr) "إرفاق ملف @" else "Mention @file")
                    }
                    OutlinedTextField(
                        value = composerText,
                        onValueChange = { composerText = it },
                        placeholder = {
                            Text(
                                if (dmState.isStreaming) (if (isAr) "وجّه الوكيل أثناء العمل…" else "Steer the running agent…")
                                else (if (isAr) "اكتب أمراً أو / أو @…" else "Type a task, /command, or @file…"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        },
                        maxLines = 4,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("agent_composer_input")
                    )
                    if (dmState.isStreaming) {
                        if (composerText.isNotBlank()) {
                            IconButton(
                                onClick = {
                                    onSteerRun(composerText.trim())
                                    composerText = ""
                                },
                                modifier = Modifier.testTag("agent_steer_btn")
                            ) {
                                Icon(Icons.AutoMirrored.Outlined.Send, contentDescription = if (isAr) "توجيه" else "Steer", tint = MaterialTheme.colorScheme.primary)
                            }
                        }
                        IconButton(
                            onClick = onStopRun,
                            modifier = Modifier.testTag("agent_stop_btn")
                        ) {
                            Icon(Icons.Outlined.Stop, contentDescription = if (isAr) "إيقاف آمن" else "Safe Stop", tint = semantic.danger)
                        }
                    } else {
                        IconButton(
                            onClick = { composerText = "${composerText.trimEnd()} /".trimStart() },
                            modifier = Modifier.testTag("agent_mic_hint_btn")
                        ) {
                            Icon(Icons.Outlined.Mic, contentDescription = if (isAr) "أوامر سريعة" else "Quick commands")
                        }
                        IconButton(
                            onClick = {
                                val text = composerText.trim()
                                if (text.isNotEmpty()) {
                                    onSendMessage(text)
                                    composerText = ""
                                }
                            },
                            enabled = composerText.isNotBlank(),
                            modifier = Modifier.testTag("agent_send_btn")
                        ) {
                            Icon(
                                Icons.AutoMirrored.Outlined.Send,
                                contentDescription = if (isAr) "إرسال" else "Send",
                                tint = if (composerText.isNotBlank()) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }

    if (showUsageSheet) {
        UsageDetailSheet(
            inTokens = dmState.lastInTokens,
            outTokens = dmState.lastOutTokens,
            cacheReadTokens = dmState.totalCacheReadTokens,
            estimatedContextTokens = dmState.estimatedContextTokens,
            contextWindow = dmState.contextWindowTokens,
            costUsd = dmState.lastCostUsd,
            isArabic = isAr,
            onDismiss = { showUsageSheet = false }
        )
    }
}
