package com.example.ui.screens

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
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Switch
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
import com.example.data.hermes.HermesServerRegistry
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus

/**
 * Hermes Agent Server setup, capability diagnostics, read-only jobs view, and SKILL.md interop (Phase F1/F3/F4).
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun HermesServersScreen(
    state: HermesServersUiState,
    onBack: () -> Unit,
    onSaveServer: (existingId: String?, name: String, url: String, apiKey: String) -> Unit,
    onTestServer: (serverId: String) -> Unit,
    onToggleEnabled: (serverId: String, enabled: Boolean) -> Unit,
    onDeleteServer: (serverId: String) -> Unit,
    onExportSkillsZip: () -> Unit,
    onImportSkillsZip: (ByteArray) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current

    var editingId by remember { mutableStateOf<String?>(null) }
    var nameInput by remember { mutableStateOf("My Hermes Server") }
    var urlInput by remember { mutableStateOf("") }
    var keyInput by remember { mutableStateOf("") }

    val zipPickerLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val bytes = runCatching { context.contentResolver.openInputStream(uri)?.use { it.readBytes() } }.getOrNull()
            if (bytes != null) onImportSkillsZip(bytes)
        }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.hermes_servers_title)) },
                navigationIcon = {
                    IconButton(
                        onClick = onBack,
                        modifier = Modifier.testTag("hermes_servers_back")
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
                item(key = "status_banner") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer)
                    ) {
                        Text(msg, modifier = Modifier.padding(12.dp), style = MaterialTheme.typography.bodyMedium)
                    }
                }
            }
            state.errorMessage?.let { err ->
                item(key = "error_banner") {
                    Card(
                        modifier = Modifier.fillMaxWidth(),
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer)
                    ) {
                        Text(
                            err,
                            modifier = Modifier.padding(12.dp),
                            color = MaterialTheme.colorScheme.onErrorContainer,
                            style = MaterialTheme.typography.bodyMedium
                        )
                    }
                }
            }

            // Honest Safety Notice
            item(key = "safety_notice") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text("Security & Control Model", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Remote Hermes servers execute their own tools remotely; local HookEngine rules cannot intercept server-side tool calls. " +
                                "Only employees explicitly marked \"Trusted for Hermes\" in Team settings may use HERMES. " +
                                "Local KeyVault API keys are never transmitted to Hermes; remote approval prompts appear only when advertised by /v1/capabilities.",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                }
            }

            // Add / Edit Server Form
            item(key = "server_form") {
                val liveStatus = ProviderUrlValidator.validateBaseUrl(urlInput.trim())
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            text = if (editingId == null) "Add Hermes Server" else "Edit Hermes Server",
                            style = MaterialTheme.typography.titleMedium
                        )
                        OutlinedTextField(
                            value = nameInput,
                            onValueChange = { nameInput = it },
                            label = { Text("Server Name") },
                            modifier = Modifier.fillMaxWidth().testTag("hermes_name_input"),
                            singleLine = true
                        )
                        OutlinedTextField(
                            value = urlInput,
                            onValueChange = { urlInput = it },
                            label = { Text("Server URL (https:// required on public hosts)") },
                            modifier = Modifier.fillMaxWidth().testTag("hermes_url_input"),
                            singleLine = true
                        )
                        when (liveStatus) {
                            UrlValidationStatus.LOCAL_CLEARTEXT_WARNING -> Text(
                                "Warning: localhost/LAN http:// detected — avoid untrusted networks.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.tertiary
                            )
                            UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED -> Text(
                                "Blocked: public hosts must use https://.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.error
                            )
                            else -> Unit
                        }
                        OutlinedTextField(
                            value = keyInput,
                            onValueChange = { keyInput = it },
                            label = { Text("API Key (stored encrypted in KeyVault)") },
                            modifier = Modifier.fillMaxWidth().testTag("hermes_key_input"),
                            singleLine = true
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    onSaveServer(editingId, nameInput, urlInput, keyInput)
                                    editingId = null
                                    keyInput = ""
                                },
                                modifier = Modifier.testTag("hermes_save_btn")
                            ) {
                                Text(stringResource(R.string.hermes_add_server))
                            }
                            if (editingId != null) {
                                TextButton(onClick = {
                                    editingId = null
                                    nameInput = "My Hermes Server"
                                    urlInput = ""
                                    keyInput = ""
                                }) {
                                    Text(stringResource(R.string.cancel_action))
                                }
                            }
                        }
                    }
                }
            }

            // Configured Servers
            items(state.servers, key = { it.entity.id }) { row ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(row.entity.name, style = MaterialTheme.typography.titleMedium)
                                Text(row.entity.baseUrl, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
                                Text("KeyVault: ${row.maskedKeyPreview} | Status: ${row.entity.lastStatus}", style = MaterialTheme.typography.bodySmall)
                            }
                            Switch(
                                checked = row.entity.enabled,
                                onCheckedChange = { onToggleEnabled(row.entity.id, it) }
                            )
                        }

                        if (state.isTestingServerId == row.entity.id) {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }

                        row.capabilities?.let { caps ->
                            if (row.lastReport?.outsideTestedRange == true) {
                                Text(
                                    "Warning: Hermes v${caps.version} is outside tested range (${HermesServerRegistry.TESTED_VERSION_MIN}..${HermesServerRegistry.TESTED_VERSION_MAX}).",
                                    color = MaterialTheme.colorScheme.error,
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                AssistChip(onClick = {}, label = { Text("v${caps.version}") })
                                if (caps.supportsRuns) AssistChip(onClick = {}, label = { Text("/v1/runs") })
                                if (caps.supportsChatCompletions) AssistChip(onClick = {}, label = { Text("/v1/chat") })
                                if (caps.supportsApprovals) AssistChip(onClick = {}, label = { Text("approvals") })
                                if (caps.supportsJobs) AssistChip(onClick = {}, label = { Text("jobs") })
                                if (caps.supportsProfiles) AssistChip(onClick = {}, label = { Text("profiles") })
                            }
                        }

                        if (row.capabilities?.supportsJobs == true && row.jobs.isNotEmpty()) {
                            Text("Hermes Scheduled Jobs (read-only)", style = MaterialTheme.typography.labelLarge)
                            row.jobs.take(5).forEach { job ->
                                Text(
                                    "• ${job.name} (${job.schedule}) — ${if (job.enabled) "enabled" else "paused"}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                        }

                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = { onTestServer(row.entity.id) },
                                modifier = Modifier.testTag("hermes_test_${row.entity.id}")
                            ) {
                                Text(stringResource(R.string.hermes_test_connection))
                            }
                            OutlinedButton(onClick = {
                                editingId = row.entity.id
                                nameInput = row.entity.name
                                urlInput = row.entity.baseUrl
                                keyInput = ""
                            }) {
                                Text(stringResource(R.string.edit_action))
                            }
                            TextButton(onClick = { onDeleteServer(row.entity.id) }) {
                                Text(stringResource(R.string.hermes_delete_server))
                            }
                        }
                    }
                }
            }

            // 3 Setup Recipes (F4)
            item(key = "recipes_header") {
                Text("Setup Recipes", style = MaterialTheme.typography.titleMedium)
            }
            items(state.recipes, key = { it.id }) { recipe ->
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(recipe.title, style = MaterialTheme.typography.titleSmall)
                        Text(recipe.summary, style = MaterialTheme.typography.bodySmall)
                        recipe.experimentalWarning?.let { warn ->
                            Text(warn, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                        }
                        Text(
                            text = recipe.commandOrTemplate,
                            fontFamily = FontFamily.Monospace,
                            style = MaterialTheme.typography.bodySmall
                        )
                        OutlinedButton(onClick = {
                            clipboard.setText(AnnotatedString(recipe.commandOrTemplate))
                        }) {
                            Text("Copy Recipe")
                        }
                    }
                }
            }

            // Skills Interoperability (F3)
            item(key = "skills_interop") {
                Card(modifier = Modifier.fillMaxWidth()) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text("Hermes Skills Interoperability", style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = "Export app SKILL.md playbooks as a .zip and extract into ~/.hermes/skills/ on your Hermes host, or import a Hermes skills .zip safely (scanned by ThreatScanner).",
                            style = MaterialTheme.typography.bodySmall
                        )
                        state.exportedZipPath?.let { path ->
                            Text("Exported: $path", fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = onExportSkillsZip,
                                modifier = Modifier.testTag("hermes_export_skills_btn")
                            ) {
                                Text(stringResource(R.string.hermes_export_skills_zip))
                            }
                            OutlinedButton(
                                onClick = { zipPickerLauncher.launch(arrayOf("application/zip", "*/*")) },
                                modifier = Modifier.testTag("hermes_import_skills_btn")
                            ) {
                                Text(stringResource(R.string.hermes_import_skills_zip))
                            }
                        }
                    }
                }
            }

            item { Spacer(modifier = Modifier.height(24.dp)) }
        }
    }
}
