package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Send
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.Image
import androidx.compose.material.icons.outlined.Stop
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaygroundScreen(
    strings: AppStrings,
    uiState: PlaygroundUiState,
    onSelectProvider: (String) -> Unit,
    onSelectModel: (String) -> Unit,
    onAttachImage: (android.content.Context, android.net.Uri) -> Unit,
    onClearAttachment: () -> Unit,
    onSendMessage: (String) -> Unit,
    onStopStreaming: () -> Unit,
    onClearHistory: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)

    val context = LocalContext.current
    var promptText by rememberSaveable { mutableStateOf("") }
    var providerMenuOpen by remember { mutableStateOf(false) }
    var modelMenuOpen by remember { mutableStateOf(false) }

    val imagePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.PickVisualMedia()
    ) { uri ->
        if (uri != null) {
            onAttachImage(context, uri)
        }
    }

    val selectedProvider = uiState.compatibleProviders.firstOrNull {
        it.provider.id == uiState.selectedProviderId
    }
    val semantic = LocalSemanticColors.current

    Column(
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_playground")
    ) {
        TopAppBar(
            title = { Text(strings.playgroundTitle, style = MaterialTheme.typography.titleMedium) },
            navigationIcon = {
                IconButton(onClick = onBack, modifier = Modifier.testTag("playground_back_btn")) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.ArrowBack,
                        contentDescription = strings.closeBtn
                    )
                }
            },
            actions = {
                IconButton(onClick = onClearHistory, modifier = Modifier.testTag("playground_clear_btn")) {
                    Icon(
                        imageVector = Icons.Outlined.DeleteSweep,
                        contentDescription = strings.playgroundClearBtn
                    )
                }
            }
        )

        // Provider + Model + Token/Cost bar
        Surface(
            color = MaterialTheme.colorScheme.surfaceVariant,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (uiState.compatibleProviders.isEmpty()) {
                    Text(
                        text = strings.playgroundNoProviderHint,
                        style = MaterialTheme.typography.bodySmall,
                        color = semantic.warning
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(modifier = Modifier.weight(1f)) {
                            OutlinedButton(
                                onClick = { providerMenuOpen = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(selectedProvider?.provider?.name ?: "Provider", maxLines = 1)
                            }
                            DropdownMenu(
                                expanded = providerMenuOpen,
                                onDismissRequest = { providerMenuOpen = false }
                            ) {
                                uiState.compatibleProviders.forEach { p ->
                                    DropdownMenuItem(
                                        text = { Text(p.provider.name) },
                                        onClick = {
                                            onSelectProvider(p.provider.id)
                                            providerMenuOpen = false
                                        }
                                    )
                                }
                            }
                        }

                        Box(modifier = Modifier.weight(1f)) {
                            OutlinedButton(
                                onClick = { modelMenuOpen = true },
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Text(uiState.selectedModelId.ifBlank { "Model ID" }, maxLines = 1)
                            }
                            DropdownMenu(
                                expanded = modelMenuOpen,
                                onDismissRequest = { modelMenuOpen = false }
                            ) {
                                selectedProvider?.models.orEmpty().forEach { m ->
                                    DropdownMenuItem(
                                        text = { Text(m.entity.modelId) },
                                        onClick = {
                                            onSelectModel(m.entity.modelId)
                                            modelMenuOpen = false
                                        }
                                    )
                                }
                            }
                        }
                    }

                    OutlinedTextField(
                        value = uiState.selectedModelId,
                        onValueChange = onSelectModel,
                        label = { Text(strings.initialModelLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("playground_model_input")
                    )
                }

                // Live token and cost counter
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = strings.playgroundTokensLabel,
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    val estSuffix = if (uiState.lastUsageEstimated) " (${strings.estimatedTag})" else ""
                    Text(
                        text = "In: ${uiState.lastInTokens} | Out: ${uiState.lastOutTokens} | $" +
                            String.format(Locale.US, "%.5f", uiState.lastCostUsd) + estSuffix,
                        style = MaterialTheme.typography.labelSmall,
                        modifier = Modifier.testTag("playground_usage_counter")
                    )
                }
            }
        }

        // Error banner
        uiState.errorMessage?.let { err ->
            Surface(
                color = semantic.danger.copy(alpha = 0.14f),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("playground_error_banner")
            ) {
                Text(
                    text = err,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.danger,
                    modifier = Modifier.padding(12.dp)
                )
            }
        }

        // Messages list
        LazyColumn(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .padding(horizontal = 12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item { Spacer(modifier = Modifier.height(6.dp)) }
            if (uiState.messages.isEmpty() && uiState.streamingBuffer.isEmpty()) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 24.dp)
                    ) {
                        Text(
                            text = strings.playgroundEmptyHint,
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(20.dp)
                        )
                    }
                }
            }

            items(uiState.messages, key = { it.id }) { msg ->
                val isChairman = msg.authorId == "chairman"
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = if (isChairman) Arrangement.End else Arrangement.Start
                ) {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = if (isChairman) {
                                MaterialTheme.colorScheme.primaryContainer
                            } else {
                                MaterialTheme.colorScheme.surface
                            }
                        ),
                        modifier = Modifier.widthIn(max = 520.dp)
                    ) {
                        Column(modifier = Modifier.padding(12.dp)) {
                            Text(
                                text = msg.authorId,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Spacer(modifier = Modifier.height(4.dp))
                            Text(
                                text = msg.content,
                                style = MaterialTheme.typography.bodyMedium
                            )
                        }
                    }
                }
            }

            if (uiState.streamingBuffer.isNotEmpty() || uiState.isStreaming) {
                item(key = "streaming_bubble") {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.Start
                    ) {
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
                            modifier = Modifier
                                .widthIn(max = 520.dp)
                                .testTag("playground_streaming_bubble")
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Text(
                                    text = "${uiState.selectedModelId} • streaming...",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = uiState.streamingBuffer.ifEmpty { "..." },
                                    style = MaterialTheme.typography.bodyMedium
                                )
                            }
                        }
                    }
                }
            }
            item { Spacer(modifier = Modifier.height(6.dp)) }
        }

        // Composer bar
        Surface(
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 4.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(12.dp)) {
                uiState.attachedImage?.let {
                    AssistChip(
                        onClick = onClearAttachment,
                        label = { Text("Image attached") },
                        trailingIcon = {
                            Icon(Icons.Outlined.Close, contentDescription = strings.cancelBtn, Modifier.size(16.dp))
                        },
                        modifier = Modifier.padding(bottom = 6.dp)
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    IconButton(
                        enabled = !uiState.isStreaming,
                        onClick = {
                            imagePicker.launch(
                                PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)
                            )
                        },
                        modifier = Modifier.testTag("playground_attach_image_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Image,
                            contentDescription = strings.playgroundAttachImage
                        )
                    }

                    OutlinedTextField(
                        value = promptText,
                        onValueChange = { promptText = it },
                        placeholder = { Text(strings.playgroundInputHint) },
                        maxLines = 4,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("playground_prompt_input")
                    )

                    if (uiState.isStreaming) {
                        Button(
                            onClick = onStopStreaming,
                            colors = ButtonDefaults.buttonColors(containerColor = semantic.danger),
                            modifier = Modifier.testTag("playground_stop_btn")
                        ) {
                            Icon(Icons.Outlined.Stop, contentDescription = strings.playgroundStopBtn)
                        }
                    } else {
                        Button(
                            enabled = promptText.isNotBlank() || uiState.attachedImage != null,
                            onClick = {
                                val toSend = promptText
                                promptText = ""
                                onSendMessage(toSend)
                            },
                            modifier = Modifier.testTag("playground_send_btn")
                        ) {
                            Icon(
                                imageVector = Icons.AutoMirrored.Outlined.Send,
                                contentDescription = strings.playgroundSendBtn
                            )
                        }
                    }
                }
            }
        }
    }
}
