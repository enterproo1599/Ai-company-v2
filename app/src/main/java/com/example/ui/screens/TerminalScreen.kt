// Ported/adapted from NousResearch/hermes-agent hermes_cli/main.py & ui-tui/
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.example.domain.engine.TerminalMode
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

private val QUICK_COMMANDS_LOCAL = listOf("help", "pwd", "ls", "ls device", "skills", "memory", "hermes-setup")
private val QUICK_COMMANDS_SHELL = listOf("pwd", "ls -la", "python3 --version", "hermes --help", "git status")

@Composable
fun TerminalScreen(
    strings: AppStrings,
    uiState: TerminalUiState,
    events: Flow<String> = emptyFlow(),
    onSelectMode: (TerminalMode) -> Unit,
    onCommandChange: (String) -> Unit,
    onWorkdirChange: (String) -> Unit,
    onInsertQuickCommand: (String) -> Unit,
    onEnableTermux: () -> Unit,
    onRunCommand: () -> Unit,
    onClearHistory: () -> Unit,
    onBack: () -> Unit
) {
    val semantic = LocalSemanticColors.current
    val clipboard = LocalClipboardManager.current
    val snackbarHostState = remember { SnackbarHostState() }
    val listState = rememberLazyListState()

    LaunchedEffect(events) {
        events.collect { snackbarHostState.showSnackbar(it) }
    }

    LaunchedEffect(uiState.entries.size) {
        if (uiState.entries.isNotEmpty()) {
            listState.animateScrollToItem(uiState.entries.lastIndex)
        }
    }

    Box(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_terminal")
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 820.dp)
                .align(Alignment.TopCenter)
                .padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("terminal_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = strings.backBtn)
                    }
                    Icon(Icons.Outlined.Terminal, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Spacer(Modifier.width(8.dp))
                    Column {
                        Text(strings.terminalTitle, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = strings.terminalSubtitle,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Row {
                    if (uiState.entries.isNotEmpty()) {
                        IconButton(
                            onClick = {
                                val transcript = uiState.entries.joinToString("\n\n") {
                                    "[${it.mode.name}] $ ${it.command}\n${it.output}"
                                }
                                clipboard.setText(AnnotatedString(transcript))
                            }
                        ) {
                            Icon(Icons.Outlined.ContentCopy, contentDescription = strings.hermesCopySetupBtn)
                        }
                        IconButton(onClick = onClearHistory, modifier = Modifier.testTag("terminal_clear_btn")) {
                            Icon(Icons.Outlined.DeleteSweep, contentDescription = strings.terminalClearBtn)
                        }
                    }
                }
            }

            // Mode selector chips
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = uiState.selectedMode == TerminalMode.LOCAL,
                    onClick = { onSelectMode(TerminalMode.LOCAL) },
                    label = { Text("Local & SAF") },
                    modifier = Modifier.testTag("terminal_mode_local")
                )
                FilterChip(
                    selected = uiState.selectedMode == TerminalMode.TERMUX,
                    onClick = { onSelectMode(TerminalMode.TERMUX) },
                    label = { Text("Termux") },
                    modifier = Modifier.testTag("terminal_mode_termux")
                )
                FilterChip(
                    selected = uiState.selectedMode == TerminalMode.HTTP_BRIDGE,
                    onClick = { onSelectMode(TerminalMode.HTTP_BRIDGE) },
                    label = { Text("HTTP Bridge") },
                    modifier = Modifier.testTag("terminal_mode_bridge")
                )
                FilterChip(
                    selected = uiState.selectedMode == TerminalMode.HERMES_PROMPT,
                    onClick = { onSelectMode(TerminalMode.HERMES_PROMPT) },
                    label = { Text("Hermes Prompt") },
                    modifier = Modifier.testTag("terminal_mode_prompt")
                )
            }

            // Status / Enable banner when Termux/Bridge disabled
            if ((uiState.selectedMode == TerminalMode.TERMUX || uiState.selectedMode == TerminalMode.HTTP_BRIDGE) && !uiState.termuxEnabled) {
                Surface(
                    color = semantic.warning.copy(alpha = 0.14f),
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (uiState.selectedMode == TerminalMode.TERMUX && !uiState.termuxInstalled) {
                                "Termux not detected on device (switch to HTTP Bridge or enable Termux)."
                            } else {
                                "Termux/Bridge execution is currently disabled in Settings."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            modifier = Modifier.weight(1f)
                        )
                        TextButton(
                            onClick = onEnableTermux,
                            modifier = Modifier.testTag("terminal_enable_termux_btn")
                        ) {
                            Text(strings.activateBtn)
                        }
                    }
                }
            }

            if (uiState.selectedMode == TerminalMode.TERMUX || uiState.selectedMode == TerminalMode.HTTP_BRIDGE) {
                OutlinedTextField(
                    value = uiState.workdirInput,
                    onValueChange = onWorkdirChange,
                    label = { Text("Working Directory (optional, default: Termux HOME)") },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace),
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
            }

            // Quick commands bar
            val quickList = if (uiState.selectedMode == TerminalMode.LOCAL) QUICK_COMMANDS_LOCAL else QUICK_COMMANDS_SHELL
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                quickList.forEach { qCmd ->
                    FilterChip(
                        selected = false,
                        onClick = { onInsertQuickCommand(qCmd) },
                        label = {
                            Text(
                                text = qCmd,
                                fontFamily = FontFamily.Monospace,
                                style = MaterialTheme.typography.labelSmall
                            )
                        }
                    )
                }
            }

            if (uiState.isRunning) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }

            // Console Output Viewport
            Card(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                shape = MaterialTheme.shapes.medium,
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceContainerLowest
                )
            ) {
                if (uiState.entries.isEmpty()) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .padding(20.dp),
                        verticalArrangement = Arrangement.Center,
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Terminal,
                            contentDescription = null,
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(36.dp)
                        )
                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = strings.terminalEmptyHint,
                            style = MaterialTheme.typography.bodySmall,
                            fontFamily = FontFamily.Monospace,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                } else {
                    SelectionContainer {
                        LazyColumn(
                            state = listState,
                            modifier = Modifier.fillMaxSize(),
                            contentPadding = PaddingValues(12.dp),
                            verticalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            items(uiState.entries, key = { it.id }) { entry ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = "[${entry.mode.name}] $ ${entry.command}",
                                            style = MaterialTheme.typography.labelMedium,
                                            fontFamily = FontFamily.Monospace,
                                            color = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Text(
                                            text = if (entry.success) "OK • ${entry.durationMs}ms" else "ERR • ${entry.durationMs}ms",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontFamily = FontFamily.Monospace,
                                            color = if (entry.success) semantic.healthy else semantic.danger
                                        )
                                    }
                                    Text(
                                        text = entry.output,
                                        style = MaterialTheme.typography.bodySmall,
                                        fontFamily = FontFamily.Monospace,
                                        color = if (entry.success) MaterialTheme.colorScheme.onSurface else semantic.danger
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Command Editor Bar
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.Bottom
            ) {
                OutlinedTextField(
                    value = uiState.commandInput,
                    onValueChange = onCommandChange,
                    placeholder = { Text(strings.terminalHint, fontFamily = FontFamily.Monospace) },
                    textStyle = TextStyle(fontFamily = FontFamily.Monospace),
                    minLines = 1,
                    maxLines = 4,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("terminal_command_input")
                )
                Button(
                    enabled = uiState.commandInput.isNotBlank() && !uiState.isRunning,
                    onClick = onRunCommand,
                    modifier = Modifier
                        .height(52.dp)
                        .testTag("terminal_run_btn")
                ) {
                    Icon(Icons.Outlined.PlayArrow, contentDescription = strings.terminalRunBtn, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.terminalRunBtn)
                }
            }
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier.align(Alignment.BottomCenter)
        )
    }
}
