// Ported/adapted from NousResearch/hermes-agent cli/config & tools/mcp & gateway
// Upstream commit: e84079c39520fd83a678a41cbeaab2c01dc4c114
package com.example.ui.screens

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Hub
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Psychology
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Send
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.mcp.McpToolRegistryAdapter
import com.example.data.tools.RoleScopedToolExecutor
import com.example.domain.engine.HermesMemoryEngine
import com.example.domain.engine.SkillManager
import com.example.ui.theme.AppStrings

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HermesSettingsSection(
    strings: AppStrings,
    hermesState: HermesSettingsState,
    termuxSetupCommands: String,
    onToggleSetting: (String, Boolean) -> Unit,
    onOpenOperations: () -> Unit,
    onOpenSkills: () -> Unit,
    onOpenAutomations: () -> Unit,
    onMountFolder: (Uri, String?, Boolean) -> Unit,
    onUnmountFolder: (String) -> Unit,
    onSaveMcpServer: (String, String, String, String?) -> Unit,
    onSyncMcpServer: (String) -> Unit,
    onToggleMcpServer: (String, Boolean) -> Unit,
    onDeleteMcpServer: (String) -> Unit,
    onSaveTermuxSettings: (String, String, String, String?, Boolean) -> Unit,
    onTestTermuxBridge: () -> Unit,
    onSaveTelegramSettings: (Boolean, String, String?) -> Unit,
    onTestTelegram: () -> Unit,
    onPollTelegram: () -> Unit,
    onShowMessage: (String) -> Unit,
    onOpenTerminal: () -> Unit = {}
) {
    val clipboard = LocalClipboardManager.current
    var mountReadOnly by remember { mutableStateOf(false) }
    var showAddMcpDialog by remember { mutableStateOf(false) }

    var bridgeUrlInput by remember(hermesState.bridgeUrl) { mutableStateOf(hermesState.bridgeUrl) }
    var allowlistInput by remember(hermesState.termuxAllowlist) { mutableStateOf(hermesState.termuxAllowlist) }
    var bridgeTokenInput by remember { mutableStateOf("") }
    var termuxMode by remember(hermesState.termuxMode) { mutableStateOf(hermesState.termuxMode) }

    var telegramChatsInput by remember(hermesState.telegramAllowedChats) { mutableStateOf(hermesState.telegramAllowedChats) }
    var telegramTokenInput by remember { mutableStateOf("") }

    val folderPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocumentTree()
    ) { uri ->
        if (uri != null) {
            onMountFolder(uri, null, mountReadOnly)
        }
    }

    // 1. Hermes Brain Core Card
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Psychology, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(strings.hermesSettingsTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.hermesSettingsSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            SettingSwitchRow(
                label = strings.hermesBrainEnabledLabel,
                checked = hermesState.hermesBrainEnabled,
                onCheckedChange = { onToggleSetting(RoleScopedToolExecutor.KEY_HERMES_BRAIN_ENABLED, it) },
                testTag = "switch_hermes_brain"
            )
            SettingSwitchRow(
                label = strings.hermesSkillsEnabledLabel,
                checked = hermesState.skillsEnabled,
                onCheckedChange = { onToggleSetting(SkillManager.KEY_SKILLS_ENABLED, it) },
                testTag = "switch_hermes_skills"
            )
            SettingSwitchRow(
                label = strings.hermesAutoSkillLabel,
                checked = hermesState.autoSkillCreate,
                onCheckedChange = { onToggleSetting(SkillManager.KEY_AUTO_SKILL_CREATE, it) },
                testTag = "switch_hermes_auto_skill"
            )
            SettingSwitchRow(
                label = strings.hermesMemoryNudgeLabel,
                checked = hermesState.memoryNudgeEnabled,
                onCheckedChange = { onToggleSetting(HermesMemoryEngine.KEY_MEMORY_NUDGE_ENABLED, it) },
                testTag = "switch_hermes_memory_nudge"
            )

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(onClick = onOpenOperations, modifier = Modifier.testTag("settings_open_operations_btn")) {
                    Icon(Icons.Outlined.MonitorHeart, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.hermesOpenOperationsBtn)
                }
                OutlinedButton(onClick = onOpenSkills, modifier = Modifier.testTag("settings_open_skills_btn")) {
                    Icon(Icons.Outlined.AutoAwesome, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.hermesOpenSkillsBtn)
                }
                OutlinedButton(onClick = onOpenAutomations, modifier = Modifier.testTag("settings_open_automations_btn")) {
                    Icon(Icons.Outlined.Schedule, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.hermesOpenAutomationsBtn)
                }
                OutlinedButton(onClick = onOpenTerminal, modifier = Modifier.testTag("settings_open_terminal_btn")) {
                    Icon(Icons.Outlined.Terminal, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.terminalOpenBtn)
                }
            }
        }
    }

    // 2. Mounted Phone Folders (SAF)
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.FolderOpen, null, tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(strings.hermesFoldersTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.hermesFoldersSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Checkbox(checked = mountReadOnly, onCheckedChange = { mountReadOnly = it })
                Text(strings.hermesMountReadOnlyLabel, style = MaterialTheme.typography.bodySmall)
            }
            SettingSwitchRow(
                label = "Require Chairman approval for device.write",
                checked = hermesState.requireDeviceWriteApproval,
                onCheckedChange = { onToggleSetting(RoleScopedToolExecutor.KEY_REQUIRE_DEVICE_WRITE_APPROVAL, it) },
                testTag = "switch_device_write_approval"
            )
            Button(
                onClick = { folderPickerLauncher.launch(null) },
                modifier = Modifier.testTag("mount_phone_folder_btn")
            ) {
                Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.hermesMountFolderBtn)
            }
            hermesState.mountedFolders.forEach { folder ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.small
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(folder.label, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "${if (folder.readOnly) "Read-Only" else "Read/Write"} • ${folder.treeUri.take(48)}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(onClick = { onUnmountFolder(folder.id) }) {
                            Icon(Icons.Outlined.Delete, contentDescription = strings.deleteBtn)
                        }
                    }
                }
            }
        }
    }

    // 3. Cloud MCP Servers
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Hub, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(strings.hermesMcpTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.hermesMcpSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            SettingSwitchRow(
                label = "Enable Cloud MCP tools in agent registry",
                checked = hermesState.mcpEnabled,
                onCheckedChange = { onToggleSetting(McpToolRegistryAdapter.KEY_MCP_ENABLED, it) },
                testTag = "switch_hermes_mcp"
            )
            Button(
                onClick = { showAddMcpDialog = true },
                modifier = Modifier.testTag("add_mcp_server_btn")
            ) {
                Icon(Icons.Outlined.Add, null, Modifier.size(16.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.hermesAddMcpBtn)
            }
            hermesState.mcpServers.forEach { server ->
                Surface(
                    color = MaterialTheme.colorScheme.surfaceContainerLow,
                    shape = MaterialTheme.shapes.small
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(10.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(server.name, style = MaterialTheme.typography.titleSmall)
                            Text(
                                text = "${server.url} • ${server.lastStatus}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(onClick = { onSyncMcpServer(server.id) }) {
                                Icon(Icons.Outlined.Sync, contentDescription = strings.hermesSyncMcpBtn)
                            }
                            Switch(
                                checked = server.enabled,
                                onCheckedChange = { onToggleMcpServer(server.id, it) }
                            )
                            IconButton(onClick = { onDeleteMcpServer(server.id) }) {
                                Icon(Icons.Outlined.Delete, contentDescription = strings.deleteBtn)
                            }
                        }
                    }
                }
            }
        }
    }

    // 4. Termux & Hermes Bridge
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Terminal, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(strings.hermesTermuxTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.hermesTermuxSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            Text(
                text = if (hermesState.termuxInstalled) {
                    "Internal Terminal Ready • External Termux app also detected (com.termux)"
                } else {
                    "Internal Command Terminal Ready (employees can run commands directly without external Termux)"
                },
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.primary
            )
            SettingSwitchRow(
                label = strings.hermesTermuxEnableLabel,
                checked = hermesState.termuxEnabled,
                onCheckedChange = { onToggleSetting(RoleScopedToolExecutor.KEY_TERMUX_ENABLED, it) },
                testTag = "switch_termux_enabled"
            )
            SettingSwitchRow(
                label = strings.hermesTermuxRequireApprovalLabel,
                checked = hermesState.termuxRequireApproval,
                onCheckedChange = { onToggleSetting("hermes_termux_require_approval", it) },
                testTag = "switch_termux_require_approval"
            )
            Text(strings.hermesTermuxModeLabel, style = MaterialTheme.typography.labelSmall)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                FilterChip(
                    selected = termuxMode == "INTERNAL",
                    onClick = { termuxMode = "INTERNAL" },
                    label = { Text("Internal Terminal") }
                )
                FilterChip(
                    selected = termuxMode == "TERMUX_INTENT",
                    onClick = { termuxMode = "TERMUX_INTENT" },
                    label = { Text("Termux Intent") }
                )
                FilterChip(
                    selected = termuxMode == "HTTP_BRIDGE",
                    onClick = { termuxMode = "HTTP_BRIDGE" },
                    label = { Text("HTTP Bridge") }
                )
            }
            OutlinedTextField(
                value = bridgeUrlInput,
                onValueChange = { bridgeUrlInput = it },
                label = { Text(strings.hermesBridgeUrlLabel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = allowlistInput,
                onValueChange = { allowlistInput = it },
                label = { Text(strings.hermesAllowlistLabel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = bridgeTokenInput,
                onValueChange = { bridgeTokenInput = it },
                label = { Text("Bridge Token (${hermesState.bridgeTokenMask ?: "none"})") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        onSaveTermuxSettings(
                            termuxMode,
                            bridgeUrlInput,
                            allowlistInput,
                            bridgeTokenInput.takeIf { it.isNotBlank() },
                            hermesState.termuxRequireApproval
                        )
                        bridgeTokenInput = ""
                    },
                    modifier = Modifier.testTag("save_termux_bridge_btn")
                ) {
                    Text(strings.saveBtn)
                }
                OutlinedButton(
                    onClick = onTestTermuxBridge,
                    modifier = Modifier.testTag("test_termux_bridge_btn")
                ) {
                    Text(strings.hermesTestBridgeBtn)
                }
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(termuxSetupCommands))
                        onShowMessage("Copied Termux setup commands to clipboard.")
                    }
                ) {
                    Icon(Icons.Outlined.ContentCopy, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.hermesCopySetupBtn)
                }
                Button(
                    onClick = onOpenTerminal,
                    modifier = Modifier.testTag("termux_open_terminal_btn")
                ) {
                    Icon(Icons.Outlined.Terminal, null, Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.terminalOpenBtn)
                }
            }
        }
    }

    // 5. Optional Telegram Gateway
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
    ) {
        Column(
            modifier = Modifier.fillMaxWidth().padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Send, null, tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(12.dp))
                Column {
                    Text(strings.hermesTelegramTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.hermesTelegramSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            OutlinedTextField(
                value = telegramTokenInput,
                onValueChange = { telegramTokenInput = it },
                label = { Text("Bot Token (${hermesState.telegramTokenMask ?: "not set"})") },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = telegramChatsInput,
                onValueChange = { telegramChatsInput = it },
                label = { Text(strings.hermesTelegramChatsLabel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        onSaveTelegramSettings(true, telegramChatsInput, telegramTokenInput.takeIf { it.isNotBlank() })
                        telegramTokenInput = ""
                    }
                ) {
                    Text(strings.saveBtn)
                }
                OutlinedButton(onClick = onTestTelegram) {
                    Text(strings.hermesTelegramTestBtn)
                }
                OutlinedButton(onClick = onPollTelegram) {
                    Text(strings.hermesTelegramPollBtn)
                }
                if (hermesState.telegramEnabled) {
                    TextButton(onClick = { onToggleSetting("hermes_telegram_enabled", false) }) {
                        Text(strings.closeBtn)
                    }
                }
            }
        }
    }

    if (showAddMcpDialog) {
        var mcpName by remember { mutableStateOf("") }
        var mcpUrl by remember { mutableStateOf("https://") }
        var mcpToken by remember { mutableStateOf("") }
        AlertDialog(
            onDismissRequest = { showAddMcpDialog = false },
            title = { Text(strings.hermesAddMcpBtn) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = mcpName,
                        onValueChange = { mcpName = it },
                        label = { Text("Server Name (e.g. github)") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("input_mcp_name")
                    )
                    OutlinedTextField(
                        value = mcpUrl,
                        onValueChange = { mcpUrl = it },
                        label = { Text("HTTPS or Localhost Endpoint URL") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth().testTag("input_mcp_url")
                    )
                    OutlinedTextField(
                        value = mcpToken,
                        onValueChange = { mcpToken = it },
                        label = { Text("Bearer Token (optional)") },
                        visualTransformation = PasswordVisualTransformation(),
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            },
            confirmButton = {
                Button(
                    enabled = mcpName.isNotBlank() && mcpUrl.isNotBlank(),
                    onClick = {
                        onSaveMcpServer(mcpName, mcpUrl, "HTTP_SSE", mcpToken.takeIf { it.isNotBlank() })
                        showAddMcpDialog = false
                    },
                    modifier = Modifier.testTag("save_mcp_dialog_btn")
                ) {
                    Text(strings.saveBtn)
                }
            },
            dismissButton = {
                TextButton(onClick = { showAddMcpDialog = false }) { Text(strings.cancelBtn) }
            }
        )
    }
}

@Composable
private fun SettingSwitchRow(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    testTag: String
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = label,
            style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.weight(1f).padding(end = 8.dp)
        )
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            modifier = Modifier.testTag(testTag)
        )
    }
}
