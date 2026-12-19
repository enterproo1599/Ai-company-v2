package com.example.ui.components.agent

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AlternateEmail
import androidx.compose.material.icons.outlined.Code
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.RocketLaunch
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.ui.components.ContextMeterRing
import com.example.ui.theme.LocalSemanticColors
import java.util.Locale

data class ActiveRunSummary(
    val runId: String,
    val title: String,
    val status: String,
    val progress: Float = 0.5f,
    val detail: String = ""
)

data class SlashCommandItem(
    val command: String,
    val descriptionEn: String,
    val descriptionAr: String
)

data class MentionItem(
    val id: String,
    val kind: String, // FILE, SKILL, EMPLOYEE
    val insertText: String,
    val label: String
)

val DEFAULT_COCKPIT_SLASH_COMMANDS: List<SlashCommandItem> = listOf(
    SlashCommandItem("/solo", "Run directly with the active specialist", "تشغيل مباشر مع المختص النشط"),
    SlashCommandItem("/project", "Escalate to multi-department project pipeline", "تحويل إلى مشروع متعدد الأقسام"),
    SlashCommandItem("/plan", "Read-only planning mode before execution", "وضع التخطيط للقراءة فقط قبل التنفيذ"),
    SlashCommandItem("/compress", "Compact context history now", "ضغط سياق المحادثة الآن"),
    SlashCommandItem("/usage", "Show tokens, cache hit % and cost", "عرض الاستهلاك والكاش والتكلفة"),
    SlashCommandItem("/model", "Switch active provider/model", "تبديل النموذج النشط"),
    SlashCommandItem("/engine", "Toggle Native vs Hermes engine", "التبديل بين المحرك المحلي وهيرمس"),
    SlashCommandItem("/skills", "Open Skills library", "فتح مكتبة المهارات"),
    SlashCommandItem("/memory", "Open Memory & Recall", "فتح الذاكرة والاسترجاع"),
    SlashCommandItem("/rules", "Edit COMPANY_RULES / PROJECT_RULES", "تحرير قواعد الشركة والمشروع"),
    SlashCommandItem("/selftest", "Open Quality Lab eval suite", "فتح مختبر الجودة والتقييم"),
    SlashCommandItem("/help", "List available slash commands", "عرض قائمة الأوامر المتاحة")
)

/**
 * Context meter wrapper (Phase H2) tapping opens /usage details.
 */
@Composable
fun ContextMeter(
    estimatedTokens: Int,
    contextWindow: Int,
    modifier: Modifier = Modifier,
    warningUnknownWindow: Boolean = false,
    onClick: (() -> Unit)? = null
) {
    val pct = if (contextWindow > 0) {
        ((estimatedTokens.toDouble() / contextWindow) * 100.0).toInt().coerceIn(0, 100)
    } else 0
    ContextMeterRing(
        percent = pct,
        ringSize = 20.dp,
        warningUnknownWindow = warningUnknownWindow,
        onClick = onClick,
        modifier = modifier
    )
}

/**
 * Compact cost & cache-hit chip (Phase H2) tapping opens /usage details.
 */
@Composable
fun CostChip(
    costUsd: Double,
    cacheHitPercent: Int = 0,
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null
) {
    val label = buildString {
        append(String.format(Locale.US, "$%.3f", costUsd))
        if (cacheHitPercent > 0) append(" · ${cacheHitPercent}%c")
    }
    Surface(
        color = MaterialTheme.colorScheme.secondaryContainer,
        shape = MaterialTheme.shapes.small,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .testTag("cost_chip")
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSecondaryContainer,
            maxLines = 1,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun UsageDetailSheet(
    inTokens: Int,
    outTokens: Int,
    cacheReadTokens: Int,
    estimatedContextTokens: Int,
    contextWindow: Int,
    costUsd: Double,
    isArabic: Boolean,
    onDismiss: () -> Unit
) {
    val cachePct = if (inTokens > 0) ((cacheReadTokens.toDouble() / inTokens) * 100.0).toInt().coerceIn(0, 100) else 0
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp, vertical = 12.dp)
                .testTag("usage_detail_sheet"),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = if (isArabic) "تفاصيل الاستهلاك (/usage)" else "Usage Breakdown (/usage)",
                style = MaterialTheme.typography.titleMedium
            )
            Text(text = "Input tokens: $inTokens", style = MaterialTheme.typography.bodyMedium)
            Text(text = "Output tokens: $outTokens", style = MaterialTheme.typography.bodyMedium)
            Text(text = "Cache read tokens: $cacheReadTokens ($cachePct%)", style = MaterialTheme.typography.bodyMedium)
            Text(text = "Context window: $estimatedContextTokens / $contextWindow", style = MaterialTheme.typography.bodyMedium)
            Text(
                text = String.format(Locale.US, "Estimated cost: $%.4f", costUsd),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary
            )
            Spacer(modifier = Modifier.height(16.dp))
        }
    }
}

/**
 * Floating pill button & sheet showing active background runs (Phase H2).
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunTray(
    activeRuns: List<ActiveRunSummary>,
    modifier: Modifier = Modifier,
    isArabic: Boolean = false,
    onStopRun: (String) -> Unit = {},
    onOpenRun: (String) -> Unit = {}
) {
    if (activeRuns.isEmpty()) return
    var showSheet by remember { mutableStateOf(false) }

    Surface(
        color = MaterialTheme.colorScheme.primary,
        shape = MaterialTheme.shapes.large,
        tonalElevation = 4.dp,
        modifier = modifier
            .minimumInteractiveComponentSize()
            .clickable { showSheet = true }
            .testTag("run_tray_pill")
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                Icons.Outlined.PlayArrow,
                contentDescription = if (isArabic) "التشغيلات النشطة" else "Active runs",
                tint = MaterialTheme.colorScheme.onPrimary,
                modifier = Modifier.size(16.dp)
            )
            Text(
                text = "${activeRuns.size}",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onPrimary
            )
        }
    }

    if (showSheet) {
        ModalBottomSheet(onDismissRequest = { showSheet = false }) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .testTag("run_tray_sheet"),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = if (isArabic) "التشغيلات النشطة في الخلفية" else "Active Background Runs",
                    style = MaterialTheme.typography.titleMedium
                )
                activeRuns.forEach { run ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(run.title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text("${run.status} · ${run.detail}", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { onStopRun(run.runId) }) {
                                    Icon(Icons.Outlined.Stop, contentDescription = "Stop", tint = LocalSemanticColors.current.danger)
                                }
                                TextButton(onClick = {
                                    showSheet = false
                                    onOpenRun(run.runId)
                                }) {
                                    Text(if (isArabic) "فتح" else "Open")
                                }
                            }
                            LinearProgressIndicator(progress = { run.progress.coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth())
                        }
                    }
                }
                Spacer(modifier = Modifier.height(16.dp))
            }
        }
    }
}

@Composable
fun SlashPalette(
    query: String,
    commands: List<SlashCommandItem> = DEFAULT_COCKPIT_SLASH_COMMANDS,
    isArabic: Boolean = false,
    onSelect: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val cleanQuery = query.trim().lowercase(Locale.ROOT)
    val matches = remember(cleanQuery, commands) {
        if (cleanQuery.isBlank() || cleanQuery == "/") commands
        else commands.filter { it.command.startsWith(cleanQuery) || it.command.contains(cleanQuery.removePrefix("/")) }
    }
    if (matches.isEmpty()) return

    Surface(
        tonalElevation = 4.dp,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 220.dp)
            .testTag("slash_palette")
    ) {
        LazyColumn(modifier = Modifier.padding(vertical = 4.dp)) {
            items(matches, key = { it.command }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clickable { onSelect(item.command) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(Icons.Outlined.Code, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
                    Text(item.command, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                    Text(
                        text = if (isArabic) item.descriptionAr else item.descriptionEn,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
fun MentionPicker(
    query: String,
    items: List<MentionItem>,
    modifier: Modifier = Modifier,
    onSelect: (MentionItem) -> Unit
) {
    val clean = query.trim().removePrefix("@").lowercase(Locale.ROOT)
    val matches = remember(clean, items) {
        if (clean.isBlank()) items.take(8)
        else items.filter { it.label.lowercase(Locale.ROOT).contains(clean) || it.insertText.lowercase(Locale.ROOT).contains(clean) }.take(8)
    }
    if (matches.isEmpty()) return

    Surface(
        tonalElevation = 4.dp,
        shape = MaterialTheme.shapes.medium,
        modifier = modifier
            .fillMaxWidth()
            .heightIn(max = 200.dp)
            .testTag("mention_picker")
    ) {
        LazyColumn(modifier = Modifier.padding(vertical = 4.dp)) {
            items(matches, key = { it.id }) { item ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .minimumInteractiveComponentSize()
                        .clickable { onSelect(item) }
                        .padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Icon(Icons.Outlined.AlternateEmail, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.secondary)
                    Text(item.kind, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.secondary)
                    Text(item.label, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
        }
    }
}

/**
 * First-launch 3-step guided onboarding card (Phase H3).
 */
@Composable
fun CockpitOnboardingCard(
    hasModel: Boolean,
    isArabic: Boolean,
    onConnectModel: () -> Unit,
    onSetupRuntime: () -> Unit,
    onRunSampleTask: () -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier
) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = modifier
            .fillMaxWidth()
            .testTag("cockpit_onboarding_card")
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Icon(Icons.Outlined.RocketLaunch, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                Text(
                    text = if (isArabic) "مرحباً بك في قمرة الوكيل" else "Welcome to the Agent Cockpit",
                    style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f)
                )
                TextButton(onClick = onDismiss) { Text(if (isArabic) "إخفاء" else "Hide") }
            }
            Text(
                text = if (isArabic) {
                    "1) اربط نموذج ذكاء اصطناعي  ·  2) جهّز بيئة التنفيذ (أو تخطَّ)  ·  3) جرّب مهمة CSV وExcel."
                } else {
                    "1) Connect a model  ·  2) Set up execution (or skip)  ·  3) Run a sample CSV → Excel task."
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (!hasModel) {
                    Button(onClick = onConnectModel, modifier = Modifier.testTag("onboarding_connect_model_btn")) {
                        Text(if (isArabic) "ربط نموذج" else "Connect model")
                    }
                }
                OutlinedButton(onClick = onSetupRuntime, modifier = Modifier.testTag("onboarding_setup_runtime_btn")) {
                    Text(if (isArabic) "إعداد التشغيل" else "Setup runtime")
                }
                OutlinedButton(onClick = onRunSampleTask, modifier = Modifier.testTag("onboarding_sample_task_btn")) {
                    Text(if (isArabic) "مهمة تجريبية" else "Sample task")
                }
            }
        }
    }
}
