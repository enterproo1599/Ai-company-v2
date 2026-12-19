package com.example.ui.screens

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.domain.engine.TraceStepEntry

/**
 * Run Inspector screen (Phase A3): timeline of steps, error-only filter, hook verdicts,
 * token/cost/cache metrics per step, copy debug bundle, and re-run from step N.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RunInspectorScreen(
    runId: String,
    steps: List<TraceStepEntry>,
    onBack: () -> Unit,
    onCopyDebugBundle: () -> Unit,
    onRerunFromStep: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    var errorsOnly by remember { mutableStateOf(false) }
    val filtered = remember(steps, errorsOnly) {
        if (!errorsOnly) steps
        else steps.filter { entry ->
            entry.toolResults.any { !it.success } || entry.hookVerdicts.any { it.contains("FAIL") || it.contains("WARN") || it.contains("BLOCK") }
        }
    }
    val totalIn = steps.sumOf { it.usage.inTokens }
    val totalOut = steps.sumOf { it.usage.outTokens }
    val totalCache = steps.sumOf { it.usage.cacheReadTokens }
    val totalCost = steps.sumOf { it.usage.costUsd }
    val cachePct = if (totalIn > 0) ((totalCache.toDouble() / totalIn) * 100.0).toInt().coerceIn(0, 100) else 0

    Scaffold(
        modifier = modifier.fillMaxSize().testTag("screen_run_inspector"),
        topBar = {
            TopAppBar(
                title = { Text("Run Inspector · ${runId.take(12)}") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("run_inspector_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                    }
                },
                actions = {
                    IconButton(onClick = onCopyDebugBundle, modifier = Modifier.testTag("copy_debug_bundle_btn")) {
                        Icon(Icons.Outlined.ContentCopy, contentDescription = "Copy debug bundle")
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 16.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text("In: $totalIn · Out: $totalOut", style = MaterialTheme.typography.labelMedium)
                    Text("Cached: $cachePct%", style = MaterialTheme.typography.labelMedium)
                    Text("$${"%.4f".format(totalCost)}", style = MaterialTheme.typography.labelMedium)
                }
            }
            Spacer(Modifier.height(8.dp))
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                FilterChip(
                    selected = !errorsOnly,
                    onClick = { errorsOnly = false },
                    label = { Text("All (${steps.size})") },
                    modifier = Modifier.testTag("filter_all_steps")
                )
                FilterChip(
                    selected = errorsOnly,
                    onClick = { errorsOnly = true },
                    label = { Text("Errors only") },
                    modifier = Modifier.testTag("filter_errors_only")
                )
            }
            Spacer(Modifier.height(8.dp))
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("run_inspector_list"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filtered, key = { "${it.step}_${it.role}_${it.t}" }) { entry ->
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text(
                                    "Step ${entry.step} · ${entry.role.uppercase()} (${entry.engine})",
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Text(
                                    "${entry.ms}ms · tools:${entry.toolsSentCount}",
                                    style = MaterialTheme.typography.labelSmall
                                )
                            }
                            if (entry.usage.inTokens > 0 || entry.usage.outTokens > 0) {
                                Text(
                                    "tokens in=${entry.usage.inTokens} out=${entry.usage.outTokens} cache=${entry.usage.cacheReadTokens} $${"%.4f".format(entry.usage.costUsd)}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontFamily = FontFamily.Monospace
                                )
                            }
                            entry.text?.let {
                                Text(it.take(400), style = MaterialTheme.typography.bodySmall)
                            }
                            entry.toolCalls.forEach { tc ->
                                Text("→ ${tc.name}(${tc.argsSummary.take(120)})", style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                            }
                            entry.toolResults.forEach { tr ->
                                val status = if (tr.success) "✓" else "✗"
                                Text(
                                    "$status ${tr.name} (${tr.durationMs}ms): ${tr.preview.take(240)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    fontFamily = FontFamily.Monospace,
                                    color = if (tr.success) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.error
                                )
                            }
                            entry.hookVerdicts.forEach { hv ->
                                Text(
                                    "HOOK: $hv",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.tertiary
                                )
                            }
                            OutlinedButton(
                                onClick = { onRerunFromStep(entry.step) },
                                modifier = Modifier.testTag("rerun_step_${entry.step}")
                            ) {
                                Text("Re-run from step ${entry.step}")
                            }
                        }
                    }
                }
            }
        }
    }
}
