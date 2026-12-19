package com.example.ui.screens

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Build
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material.icons.outlined.FactCheck
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.engine.RuntimeFacts
import com.example.domain.models.AppLanguage
import com.example.ui.theme.LocalSemanticColors

/**
 * Work hub tab (Phase H1): segmented control uniting Projects/Kanban/Deliveries, Meetings, and Project Files.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun WorkHubScreen(
    language: AppLanguage,
    initialSegment: Int = 0,
    projectsContent: @Composable () -> Unit,
    meetingsContent: @Composable () -> Unit,
    filesContent: @Composable () -> Unit
) {
    var selected by remember(initialSegment) { mutableIntStateOf(initialSegment.coerceIn(0, 2)) }
    val isAr = language == AppLanguage.AR
    val labels = if (isAr) listOf("المشاريع", "الاجتماعات", "الملفات") else listOf("Projects", "Meetings", "Files")

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_work_hub")
    ) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            labels.forEachIndexed { idx, label ->
                SegmentedButton(
                    selected = selected == idx,
                    onClick = { selected = idx },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = labels.size),
                    modifier = Modifier.testTag("work_segment_$idx")
                ) {
                    Text(label, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        when (selected) {
            0 -> projectsContent()
            1 -> meetingsContent()
            else -> filesContent()
        }
    }
}

/**
 * Library hub tab (Phase H1): Skills, Learning Inbox, Memory & Rules, and Generated Files.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun LibraryHubScreen(
    language: AppLanguage,
    pendingInboxCount: Int,
    initialSegment: Int = 0,
    onOpenSkills: () -> Unit,
    onOpenLearningInbox: () -> Unit,
    onOpenSettingsRules: () -> Unit,
    onAddCuratedMemory: (String, String) -> Unit,
    filesContent: @Composable () -> Unit
) {
    var selected by remember(initialSegment) { mutableIntStateOf(initialSegment.coerceIn(0, 2)) }
    val isAr = language == AppLanguage.AR
    val labels = if (isAr) listOf("المعرفة", "صندوق التعلم", "الملفات") else listOf("Knowledge", "Inbox", "Files")

    var memKey by remember { mutableStateOf("") }
    var memVal by remember { mutableStateOf("") }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_library_hub")
    ) {
        SingleChoiceSegmentedButtonRow(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp)
        ) {
            labels.forEachIndexed { idx, label ->
                val text = if (idx == 1 && pendingInboxCount > 0) "$label ($pendingInboxCount)" else label
                SegmentedButton(
                    selected = selected == idx,
                    onClick = { selected = idx },
                    shape = SegmentedButtonDefaults.itemShape(index = idx, count = labels.size),
                    modifier = Modifier.testTag("library_segment_$idx")
                ) {
                    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
        when (selected) {
            0 -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    HubActionCard(
                        icon = Icons.Outlined.AutoAwesome,
                        title = if (isAr) "المهارات (Skills)" else "Skills Library",
                        subtitle = if (isAr) "مهارات قابلة للتطوير والإصدارات والبحث BM25" else "Progressive disclosure skills, versions & patches",
                        testTag = "library_open_skills_card",
                        onClick = onOpenSkills
                    )
                }
                item {
                    HubActionCard(
                        icon = Icons.Outlined.FactCheck,
                        title = if (isAr) "صندوق التعلم والمراجعة" else "Learning Inbox",
                        subtitle = if (isAr) "$pendingInboxCount عناصر بانتظار المراجعة أو التراجع" else "$pendingInboxCount item(s) pending review or rollback",
                        testTag = "library_open_inbox_card",
                        onClick = onOpenLearningInbox
                    )
                }
                item {
                    HubActionCard(
                        icon = Icons.Outlined.Build,
                        title = if (isAr) "القواعد (COMPANY_RULES / PROJECT_RULES)" else "Rules (COMPANY_RULES / PROJECT_RULES)",
                        subtitle = if (isAr) "تحرير سياسات الأمان والعمل الملزمة للوكيل" else "Edit pinned safety and project rules",
                        testTag = "library_open_rules_card",
                        onClick = onOpenSettingsRules
                    )
                }
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = if (isAr) "إضافة ذاكرة منسّقة (MEMORY / USER)" else "Add Curated Memory (MEMORY / USER)",
                                style = MaterialTheme.typography.titleSmall
                            )
                            OutlinedTextField(
                                value = memKey,
                                onValueChange = { memKey = it },
                                label = { Text(if (isAr) "المفتاح" else "Key / Topic") },
                                singleLine = true,
                                modifier = Modifier.fillMaxWidth().testTag("library_memory_key_input")
                            )
                            OutlinedTextField(
                                value = memVal,
                                onValueChange = { memVal = it },
                                label = { Text(if (isAr) "الملاحظة الدائمة" else "Persistent note") },
                                minLines = 2,
                                modifier = Modifier.fillMaxWidth().testTag("library_memory_value_input")
                            )
                            Button(
                                onClick = {
                                    if (memKey.isNotBlank() && memVal.isNotBlank()) {
                                        onAddCuratedMemory(memKey.trim(), memVal.trim())
                                        memKey = ""
                                        memVal = ""
                                    }
                                },
                                enabled = memKey.isNotBlank() && memVal.isNotBlank(),
                                modifier = Modifier.testTag("library_save_memory_btn")
                            ) {
                                Text(if (isAr) "حفظ في الذاكرة" else "Save Memory")
                            }
                        }
                    }
                }
            }
            1 -> LazyColumn(
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    HubActionCard(
                        icon = Icons.Outlined.FactCheck,
                        title = if (isAr) "فتح صندوق التعلم الكامل" else "Open Full Learning Inbox",
                        subtitle = if (isAr) "مراجعة الفروقات، قبول، تعديل، رفض، تراجع، ونسيان موضوع" else "Diff previews, accept/edit/reject/rollback & forget X",
                        testTag = "library_inbox_full_btn",
                        onClick = onOpenLearningInbox
                    )
                }
            }
            else -> filesContent()
        }
    }
}

/**
 * Runtime hub tab (Phase H1): exact ordered cards per the Cockpit specification:
 * Execution -> Hermes servers -> MCP servers -> Automations -> Telegram -> Terminal -> Quality Lab -> Activity/Audit.
 */
@Composable
fun RuntimeHubScreen(
    language: AppLanguage,
    runtimeFacts: RuntimeFacts,
    hermesServersCount: Int,
    automationsCount: Int,
    activeOperationsCount: Int,
    onOpenRuntimeSetup: () -> Unit,
    onOpenHermesServers: () -> Unit,
    onOpenMcpSettings: () -> Unit,
    onOpenAutomations: () -> Unit,
    onOpenTelegramSettings: () -> Unit,
    onOpenTerminal: () -> Unit,
    onOpenQualityLab: () -> Unit,
    onOpenActivity: () -> Unit,
    onOpenAuditLog: () -> Unit
) {
    val isAr = language == AppLanguage.AR
    val semantic = LocalSemanticColors.current
    val backendHealthy = runtimeFacts.backendName != "internal_sandbox" ||
        !runtimeFacts.pythonVersion.isNullOrBlank() ||
        !runtimeFacts.nodeVersion.isNullOrBlank()

    LazyColumn(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_runtime_hub"),
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 1. Execution Status & Wizard Card
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth().testTag("runtime_card_execution")
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(
                            Icons.Outlined.MonitorHeart,
                            contentDescription = null,
                            tint = if (backendHealthy) semantic.healthy else semantic.warning
                        )
                        Text(
                            text = if (isAr) "بيئة التنفيذ (${runtimeFacts.backendName})" else "Execution (${runtimeFacts.backendName})",
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.weight(1f)
                        )
                        Surface(
                            color = (if (backendHealthy) semantic.healthy else semantic.warning).copy(alpha = 0.16f),
                            shape = MaterialTheme.shapes.small
                        ) {
                            Text(
                                text = if (backendHealthy) "OK" else "SANDBOX",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (backendHealthy) semantic.healthy else semantic.warning,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
                            )
                        }
                    }
                    Text(
                        text = "Python: ${runtimeFacts.pythonVersion ?: "—"} · Node: ${runtimeFacts.nodeVersion ?: "—"} · Git: ${runtimeFacts.gitVersion ?: "—"}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = onOpenRuntimeSetup, modifier = Modifier.testTag("runtime_fix_wizard_btn")) {
                            Text(if (isAr) "إصلاح / المعالج" else "Fix / Re-run wizard")
                        }
                    }
                }
            }
        }
        // 2. Hermes servers
        item {
            HubActionCard(
                icon = Icons.Outlined.Dns,
                title = if (isAr) "خوادم هيرمس (Hermes)" else "Hermes Servers",
                subtitle = if (isAr) "$hermesServersCount خادم مُسجّل" else "$hermesServersCount configured server(s)",
                testTag = "runtime_card_hermes",
                onClick = onOpenHermesServers
            )
        }
        // 3. MCP servers
        item {
            HubActionCard(
                icon = Icons.Outlined.Extension,
                title = if (isAr) "خوادم MCP" else "MCP Servers",
                subtitle = if (isAr) "إدارة ومزامنة أدوات MCP الخارجية" else "Manage & sync external MCP tools",
                testTag = "runtime_card_mcp",
                onClick = onOpenMcpSettings
            )
        }
        // 4. Automations / Cron
        item {
            HubActionCard(
                icon = Icons.Outlined.Schedule,
                title = if (isAr) "الأتمتة والجدولة" else "Automations",
                subtitle = if (isAr) "$automationsCount مهام مجدولة" else "$automationsCount scheduled automation(s)",
                testTag = "runtime_card_automations",
                onClick = onOpenAutomations
            )
        }
        // 5. Telegram gateway
        item {
            HubActionCard(
                icon = Icons.Outlined.Send,
                title = if (isAr) "بوابة تيليجرام" else "Telegram Gateway",
                subtitle = if (isAr) "إعداد البوت وقائمة المسموح لهم" else "Bot token, allowlist & pairing",
                testTag = "runtime_card_telegram",
                onClick = onOpenTelegramSettings
            )
        }
        // 6. Terminal
        item {
            HubActionCard(
                icon = Icons.Outlined.Terminal,
                title = if (isAr) "الطرفية (Terminal)" else "Terminal",
                subtitle = if (isAr) "تنفيذ الأوامر وفحص بيئة العمل" else "Interactive shell & sandbox command runner",
                testTag = "runtime_card_terminal",
                onClick = onOpenTerminal
            )
        }
        // 7. Quality Lab
        item {
            HubActionCard(
                icon = Icons.Outlined.FactCheck,
                title = if (isAr) "مختبر الجودة (Quality Lab)" else "Quality Lab",
                subtitle = if (isAr) "24 سيناريو تقييم ومؤشر موثوقية النماذج" else "24 eval scenarios & model reliability badges",
                testTag = "runtime_card_quality_lab",
                onClick = onOpenQualityLab
            )
        }
        // 8. Activity & Audit Log
        item {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                modifier = Modifier.fillMaxWidth().testTag("runtime_card_activity")
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Icon(Icons.Outlined.History, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(if (isAr) "النشاط وسجل التدقيق" else "Activity & Audit Log", style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = if (isAr) "$activeOperationsCount عمليات مسجّلة" else "$activeOperationsCount recorded operations",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedButton(onClick = onOpenActivity, modifier = Modifier.testTag("runtime_open_activity_btn")) {
                            Text(if (isAr) "النشاط" else "Activity")
                        }
                        OutlinedButton(onClick = onOpenAuditLog, modifier = Modifier.testTag("runtime_open_audit_btn")) {
                            Text(if (isAr) "سجل التدقيق" else "Audit Log")
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun HubActionCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    testTag: String,
    onClick: () -> Unit
) {
    Surface(
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 1.dp,
        shape = MaterialTheme.shapes.medium,
        modifier = Modifier
            .fillMaxWidth()
            .minimumInteractiveComponentSize()
            .clickable(onClick = onClick)
            .testTag(testTag)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 14.dp, vertical = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Icon(icon, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(
                    subtitle,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(Icons.Outlined.ChevronRight, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
