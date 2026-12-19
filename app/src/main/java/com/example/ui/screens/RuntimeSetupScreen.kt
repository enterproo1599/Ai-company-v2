package com.example.ui.screens

import android.content.Intent
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.R
import com.example.data.security.UrlValidationStatus
import com.example.domain.engine.RuntimeBackendMode
import com.example.domain.engine.TermuxSetupHelper

/**
 * Interactive Execution Runtime & Termux Setup Wizard Screen (Phase E1–E6).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RuntimeSetupScreen(
    state: RuntimeSetupUiState,
    onBack: () -> Unit,
    onRefreshProbe: () -> Unit,
    onGenerateAndCopySetup: ((String) -> Unit) -> Unit,
    onStartHealthPolling: () -> Unit,
    onStopHealthPolling: () -> Unit,
    onRunSmokeTest: () -> Unit,
    onSelectMode: (RuntimeBackendMode) -> Unit,
    onSaveRemote: (String, String, String) -> Unit,
    onTestRemote: () -> Unit,
    onResumeRun: (String) -> Unit = {},
    onDismissRun: (String) -> Unit = {},
    onRewindCheckpoint: (String, String) -> Unit = { _, _ -> }
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var remoteUrlInput by remember(state.remoteUrl) { mutableStateOf(state.remoteUrl) }
    var remoteTokenInput by remember { mutableStateOf("") }
    var remoteIpInput by remember(state.remotePinnedIp) { mutableStateOf(state.remotePinnedIp) }

    val permLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { _ ->
        onRefreshProbe()
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.runtime_setup_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("runtime_setup_back")
                    ) {
                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = stringResource(R.string.cd_back))
                    }
                }
            )
        }
    ) { padding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .widthIn(max = 760.dp)
                .padding(horizontal = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            state.statusMessage?.let { msg ->
                item(key = "banner") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                    ) {
                        Text(
                            text = msg,
                            modifier = Modifier.padding(12.dp),
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            // Runtime Facts & Sandbox Capability Disclosure (E1, E5)
            item(key = "facts") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Active Runtime & Capability Facts", style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            AssistChip(onClick = {}, label = { Text("Backend: ${state.runtimeFacts.backendName}") })
                            AssistChip(onClick = {}, label = { Text("OS: ${state.runtimeFacts.os}") })
                            AssistChip(onClick = {}, label = { Text("Python: ${state.runtimeFacts.pythonVersion ?: "absent"}") })
                            AssistChip(onClick = {}, label = { Text("Node: ${state.runtimeFacts.nodeVersion ?: "absent"}") })
                            AssistChip(onClick = {}, label = { Text("Git: ${state.runtimeFacts.gitVersion ?: "absent"}") })
                            AssistChip(onClick = {}, label = { Text("Pip: ${state.runtimeFacts.pipVersion ?: "absent"}") })
                            state.runtimeFacts.diskFreeMb?.let {
                                AssistChip(onClick = {}, label = { Text("Disk free: ${it} MB") })
                            }
                            state.runtimeFacts.sidecarVersion?.let {
                                AssistChip(onClick = {}, label = { Text("Sidecar v$it") })
                            }
                        }
                        if (state.runtimeFacts.backendName == "internal_sandbox") {
                            Text(
                                text = "Sandbox disclosure: running inside Android app sandbox only (NO python3, NO node, NO git, NO background jobs). " +
                                    "Python/Node tools are automatically hidden until Termux or Remote Runner is connected.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onRefreshProbe,
                                modifier = Modifier.testTag("runtime_probe_btn")
                            ) {
                                Text(stringResource(R.string.runtime_probe_action))
                            }
                            OutlinedButton(
                                onClick = onRunSmokeTest,
                                modifier = Modifier.testTag("runtime_smoke_btn")
                            ) {
                                Text(stringResource(R.string.runtime_smoke_action))
                            }
                        }
                        if (state.smokeResults.isNotEmpty()) {
                            state.smokeResults.forEach { item ->
                                Text(
                                    text = "${if (item.passed) "PASS" else "FAIL"} ${item.label} (exit=${item.exitCode}): ${item.stdout.ifBlank { item.stderr }}",
                                    fontFamily = FontFamily.Monospace,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }
                    }
                }
            }

            // Runtime Backend Mode Selector (E4)
            item(key = "mode_selector") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Execution Mode", style = MaterialTheme.typography.titleMedium)
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf(
                                RuntimeBackendMode.AUTO to "Auto",
                                RuntimeBackendMode.LOCAL_TERMUX to "Local Termux",
                                RuntimeBackendMode.REMOTE_RUNNER to "Remote Runner",
                                RuntimeBackendMode.SANDBOX to "Sandbox"
                            ).forEach { (mode, label) ->
                                FilterChip(
                                    selected = state.selectedMode == mode,
                                    onClick = { onSelectMode(mode) },
                                    label = { Text(label) },
                                    modifier = Modifier.testTag("mode_chip_${mode.settingValue}")
                                )
                            }
                        }
                    }
                }
            }

            // Interactive Termux Setup Wizard (E2)
            item(key = "termux_wizard") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text("Termux Setup Wizard", style = MaterialTheme.typography.titleMedium)

                        // Step 1: Detect Termux
                        Text(
                            text = if (state.envStatus.termuxInstalled) "1. Termux detected (com.termux installed)."
                            else "1. Termux not installed. Install from F-Droid or GitHub Releases (avoid outdated Play Store build).",
                            style = MaterialTheme.typography.bodyMedium
                        )
                        if (!state.envStatus.termuxInstalled) {
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                OutlinedButton(onClick = {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TermuxSetupHelper.TERMUX_FDROID_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }) { Text("F-Droid") }
                                OutlinedButton(onClick = {
                                    context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(TermuxSetupHelper.TERMUX_GITHUB_RELEASES_URL)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                                }) { Text("GitHub Releases") }
                            }
                        }

                        // Step 2: External apps commands
                        Text("2. Allow external apps in ~/.termux/termux.properties:", style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = state.externalAppsCommands.joinToString("\n"),
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(onClick = {
                                clipboard.setText(AnnotatedString(state.externalAppsCommands.joinToString("\n")))
                            }) { Text("Copy 2 Commands") }
                            OutlinedButton(
                                onClick = {
                                    TermuxSetupHelper.buildOpenTermuxIntent(context)?.let { context.startActivity(it) }
                                },
                                enabled = state.envStatus.termuxInstalled
                            ) { Text(stringResource(R.string.runtime_open_termux)) }
                        }

                        // Step 3: Permission
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "3. RUN_COMMAND permission: ${if (state.envStatus.runCommandPermissionGranted) "GRANTED" else "MISSING"}",
                                style = MaterialTheme.typography.bodyMedium
                            )
                            if (!state.envStatus.runCommandPermissionGranted) {
                                Button(onClick = { permLauncher.launch(TermuxSetupHelper.PERMISSION_RUN_COMMAND) }) {
                                    Text(stringResource(R.string.runtime_grant_permission))
                                }
                            }
                        }

                        // Step 4: One-tap random token & bootstrap command
                        Text("4. One-tap setup (python, git, nodejs, KeyVault token=${state.sidecarTokenMask}, supervisor loop & wake-lock):", style = MaterialTheme.typography.bodyMedium)
                        Button(
                            onClick = {
                                onGenerateAndCopySetup { cmd ->
                                    clipboard.setText(AnnotatedString(cmd))
                                }
                            },
                            modifier = Modifier.testTag("copy_termux_setup_btn")
                        ) {
                            Text(stringResource(R.string.runtime_copy_setup_action))
                        }

                        // Step 5: Live /health polling + log tail
                        Text("5. Poll /health (every 2s up to 60s):", style = MaterialTheme.typography.bodyMedium)
                        if (state.pollingHealth) {
                            LinearProgressIndicator(
                                progress = { (state.pollElapsedSec / 60f).coerceIn(0f, 1f) },
                                modifier = Modifier.fillMaxWidth()
                            )
                            Text("Polling /health… ${state.pollElapsedSec}s / 60s", style = MaterialTheme.typography.bodySmall)
                            OutlinedButton(onClick = onStopHealthPolling) { Text("Stop Polling") }
                        } else {
                            Button(
                                onClick = onStartHealthPolling,
                                modifier = Modifier.testTag("poll_health_btn")
                            ) {
                                Text(stringResource(R.string.runtime_poll_action))
                            }
                        }
                        state.failingStep?.let { fail ->
                            Text(fail, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                        }
                        if (state.logTail.isNotEmpty()) {
                            Text(
                                text = state.logTail.takeLast(8).joinToString("\n"),
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }

                        // Step 6: Optional Termux:Boot
                        Text("6. Optional Termux:Boot auto-start (~/.termux/boot/start_ai_company.sh):", style = MaterialTheme.typography.bodyMedium)
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(state.termuxBootCommand))
                        }) { Text("Copy Termux:Boot Script") }
                    }
                }
            }

            // Battery optimization disclosure (E3/E5)
            item(key = "battery") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Background Survival & Battery Optimization", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Android may freeze Termux background processes when battery optimization is enabled. " +
                                "Current exemption for this app: ${if (state.envStatus.batteryOptimizationIgnored) "Unrestricted" else "Optimized (disable recommended)"}. " +
                                "Keep termux-wake-lock active or use Remote Runner for multi-hour jobs.",
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedButton(onClick = {
                            context.startActivity(TermuxSetupHelper.buildBatteryOptimizationIntent(context))
                        }) {
                            Text(stringResource(R.string.runtime_battery_action))
                        }
                    }
                }
            }

            // Remote Runner Card (E4)
            item(key = "remote_runner") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Remote Runner (VPS / Docker / PC)", style = MaterialTheme.typography.titleMedium)
                        OutlinedTextField(
                            value = remoteUrlInput,
                            onValueChange = { remoteUrlInput = it },
                            label = { Text("Runner URL (https:// required for public hosts)") },
                            modifier = Modifier.fillMaxWidth().testTag("remote_url_input"),
                            singleLine = true
                        )
                        if (state.remoteUrlStatus == UrlValidationStatus.LOCAL_CLEARTEXT_WARNING) {
                            Text("Warning: using cleartext http:// on localhost/LAN.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.tertiary)
                        } else if (state.remoteUrlStatus == UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED) {
                            Text("Blocked: public hosts must use https://.", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        OutlinedTextField(
                            value = remoteTokenInput,
                            onValueChange = { remoteTokenInput = it },
                            label = { Text("Bearer Token (KeyVault: ${state.remoteTokenMask})") },
                            modifier = Modifier.fillMaxWidth().testTag("remote_token_input"),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = remoteIpInput,
                            onValueChange = { remoteIpInput = it },
                            label = { Text("Optional Pinned IP") },
                            modifier = Modifier.fillMaxWidth(),
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onSaveRemote(remoteUrlInput, remoteTokenInput, remoteIpInput) },
                                modifier = Modifier.testTag("save_remote_btn")
                            ) { Text(stringResource(R.string.runtime_save_remote)) }
                            OutlinedButton(onClick = onTestRemote) {
                                Text(stringResource(R.string.runtime_test_remote))
                            }
                            TextButton(onClick = { clipboard.setText(AnnotatedString(state.dockerRecipe)) }) {
                                Text("Copy Docker Recipe")
                            }
                        }
                    }
                }
            }

            // Interrupted Runs (E5)
            if (state.resumableRuns.isNotEmpty()) {
                item(key = "resumables") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Interrupted / Paused Runs", style = MaterialTheme.typography.titleMedium)
                            state.resumableRuns.forEach { cp ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("${cp.goal.take(60)} (${cp.status})", style = MaterialTheme.typography.bodyMedium)
                                        Text("Step ${cp.stepReached}: ${cp.pauseReason.take(80)}", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                        TextButton(onClick = { onResumeRun(cp.id) }) { Text("Resume") }
                                        TextButton(onClick = { onDismissRun(cp.id) }) { Text("Dismiss") }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Workspace Checkpoints & Rewind (E6)
            if (state.workspaceCheckpoints.isNotEmpty()) {
                item(key = "ws_checkpoints") {
                    Card(modifier = Modifier.fillMaxWidth()) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Workspace Checkpoints & Rewind", style = MaterialTheme.typography.titleMedium)
                            state.workspaceCheckpoints.take(8).forEach { cp ->
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text("[${cp.method}] ${cp.label}", style = MaterialTheme.typography.bodyMedium)
                                        Text("ID: ${cp.id}", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                                    }
                                    OutlinedButton(onClick = { onRewindCheckpoint(cp.projectId, cp.id) }) {
                                        Text("Rewind")
                                    }
                                }
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }
}
