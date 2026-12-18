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
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material.icons.outlined.UploadFile
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.room.entity.KnowledgeDocEntity
import com.example.data.tools.KnowledgeSearchHit
import com.example.data.tools.SearchProviderKind
import com.example.ui.theme.AppStrings

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SearchAndKnowledgeSettingsSection(
    strings: AppStrings,
    searchKind: SearchProviderKind,
    searchKeyMask: String?,
    allowPrivateUrls: Boolean,
    knowledgeDocs: List<KnowledgeDocEntity>,
    kbSearchResults: List<KnowledgeSearchHit>,
    onSaveSearchSettings: (SearchProviderKind, String?) -> Unit,
    onToggleAllowPrivateUrls: (Boolean) -> Unit,
    onUploadKnowledgeUri: (android.content.Context, Uri) -> Unit,
    onDeleteKnowledgeDoc: (String) -> Unit,
    onSearchKnowledge: (String) -> Unit
) {
    val context = LocalContext.current
    var selectedKind by remember(searchKind) { mutableStateOf(searchKind) }
    var searchKeyInput by remember { mutableStateOf("") }
    var kbQuery by remember { mutableStateOf("") }

    val kbPickerLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            onUploadKnowledgeUri(context, uri)
        }
    }

    // Search API Configuration Card
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.Search, null, tint = MaterialTheme.colorScheme.primary)
                Spacer(Modifier.width(10.dp))
                Column {
                    Text(strings.searchSettingsTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.searchSettingsSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                SearchProviderKind.entries.forEach { kind ->
                    FilterChip(
                        selected = selectedKind == kind,
                        onClick = { selectedKind = kind },
                        label = { Text(kind.label) },
                        modifier = Modifier.testTag("search_kind_${kind.id}")
                    )
                }
            }

            OutlinedTextField(
                value = searchKeyInput,
                onValueChange = { searchKeyInput = it },
                label = {
                    Text(
                        if (!searchKeyMask.isNullOrBlank()) {
                            "${strings.searchKeyLabel} ($searchKeyMask)"
                        } else {
                            strings.searchKeyLabel
                        }
                    )
                },
                visualTransformation = PasswordVisualTransformation(),
                singleLine = true,
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("search_api_key_input")
            )

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    strings.allowPrivateUrlsLabel,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier.weight(1f)
                )
                Switch(
                    checked = allowPrivateUrls,
                    onCheckedChange = onToggleAllowPrivateUrls,
                    modifier = Modifier.testTag("allow_private_urls_switch")
                )
            }

            Button(
                onClick = {
                    onSaveSearchSettings(selectedKind, searchKeyInput.takeIf { it.isNotBlank() })
                    searchKeyInput = ""
                },
                modifier = Modifier.testTag("save_search_settings_btn")
            ) {
                Text(strings.saveBtn)
            }
        }
    }

    // Knowledge Base (FTS4) Card
    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Outlined.MenuBook, null, tint = MaterialTheme.colorScheme.secondary)
                Spacer(Modifier.width(10.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(strings.kbTitle, style = MaterialTheme.typography.titleMedium)
                    Text(
                        strings.kbSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            OutlinedButton(
                onClick = { kbPickerLauncher.launch(arrayOf("*/*")) },
                modifier = Modifier.testTag("kb_upload_btn")
            ) {
                Icon(Icons.Outlined.UploadFile, null, Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text(strings.kbUploadBtn)
            }

            if (knowledgeDocs.isNotEmpty()) {
                knowledgeDocs.forEach { doc ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(doc.title, style = MaterialTheme.typography.labelLarge)
                            Text(
                                doc.path,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        IconButton(
                            onClick = { onDeleteKnowledgeDoc(doc.id) },
                            modifier = Modifier.testTag("kb_delete_${doc.id}")
                        ) {
                            Icon(Icons.Outlined.Delete, contentDescription = strings.deleteBtn)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = kbQuery,
                    onValueChange = { kbQuery = it },
                    label = { Text(strings.kbSearchHint) },
                    singleLine = true,
                    modifier = Modifier
                        .weight(1f)
                        .testTag("kb_search_input")
                )
                Button(
                    onClick = { onSearchKnowledge(kbQuery) },
                    modifier = Modifier.testTag("kb_search_btn")
                ) {
                    Icon(Icons.Outlined.Search, contentDescription = strings.kbSearchHint)
                }
            }

            kbSearchResults.forEach { hit ->
                Text(
                    text = "• [${hit.docTitle} #${hit.chunkIndex}] ${hit.text.take(160)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}
