package com.example.ui.screens

import androidx.compose.foundation.clickable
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.domain.eval.EvalRunRecord
import com.example.domain.eval.ReliabilityBadge

/**
 * Quality Lab screen (Phase A2): shows estimated max cost cap, live progress,
 * pass rate / avg steps / avg cost, reliability badge, and links each scenario row to Run Inspector.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun QualityLabScreen(
    modelLabel: String,
    badge: ReliabilityBadge,
    estimatedMaxCostUsd: Double,
    budgetCapUsd: Double,
    isRunning: Boolean,
    progressCompleted: Int,
    progressTotal: Int,
    records: List<EvalRunRecord>,
    onBack: () -> Unit,
    onRunSuite: () -> Unit,
    onInspectRun: (String) -> Unit,
    modifier: Modifier = Modifier
) {
    val activeRecords = records.filter { !it.skipped }
    val passRatePct = if (activeRecords.isNotEmpty()) {
        (activeRecords.count { it.passed } * 100) / activeRecords.size
    } else 0
    val avgSteps = if (activeRecords.isNotEmpty()) activeRecords.map { it.steps }.average() else 0.0
    val avgCost = if (activeRecords.isNotEmpty()) activeRecords.map { it.costUsd }.average() else 0.0

    Scaffold(
        modifier = modifier.fillMaxSize().testTag("screen_quality_lab"),
        topBar = {
            TopAppBar(
                title = { Text("Quality Lab · $modelLabel") },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("quality_lab_back")) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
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
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text("Reliability: ${badge.name}", style = MaterialTheme.typography.titleSmall)
                        Text("Pass: $passRatePct% · Avg steps: ${"%.1f".format(avgSteps)}", style = MaterialTheme.typography.labelMedium)
                    }
                    Text(
                        "Est. max cost: $${"%.2f".format(estimatedMaxCostUsd)} (cap $${"%.2f".format(budgetCapUsd)}) · Avg run: $${"%.4f".format(avgCost)}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    if (isRunning && progressTotal > 0) {
                        LinearProgressIndicator(
                            progress = { progressCompleted.toFloat() / progressTotal.toFloat() },
                            modifier = Modifier.fillMaxWidth()
                        )
                        Text("Running $progressCompleted / $progressTotal…", style = MaterialTheme.typography.labelSmall)
                    }
                    Button(
                        onClick = onRunSuite,
                        enabled = !isRunning,
                        modifier = Modifier.testTag("run_quality_lab_btn")
                    ) {
                        Text(if (isRunning) "Running…" else "Run Quality Lab")
                    }
                }
            }
            Spacer(Modifier.height(12.dp))
            LazyColumn(
                modifier = Modifier.fillMaxSize().testTag("quality_lab_results"),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(records, key = { it.id }) { rec ->
                    val statusLabel = when {
                        rec.skipped -> "SKIP (${rec.skipReason.orEmpty()})"
                        rec.passed -> "PASS"
                        else -> "FAIL"
                    }
                    Card(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(enabled = rec.tracePath != null) {
                                onInspectRun("${rec.suiteId}_${rec.scenarioId}")
                            }
                            .testTag("eval_row_${rec.scenarioId}")
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Text("${rec.scenarioId} [${rec.tag}]", style = MaterialTheme.typography.titleSmall)
                                Text(statusLabel, style = MaterialTheme.typography.labelMedium)
                            }
                            Text(
                                "steps=${rec.steps} errs=${rec.toolErrors} gate=${rec.gateFailures} cost=$${"%.4f".format(rec.costUsd)}",
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
        }
    }
}
