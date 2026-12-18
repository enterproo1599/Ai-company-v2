package com.example.ui.screens

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.data.security.ProviderUrlValidator
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.AppLanguage
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderPresets
import com.example.domain.models.ProviderType
import com.example.domain.repository.ModelSelection
import com.example.domain.repository.ModelWithCapabilities
import com.example.domain.repository.ProviderWithDetails
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors

@Composable
fun ProviderEditorDialog(
    strings: AppStrings,
    language: AppLanguage,
    existing: ProviderWithDetails?,
    onDismiss: () -> Unit,
    onSave: (
        existingId: String?,
        type: ProviderType,
        name: String,
        baseUrl: String,
        plainKey: String?,
        enabled: Boolean,
        initialModelId: String?
    ) -> Unit
) {
    var selectedPresetId by remember {
        mutableStateOf(
            if (existing == null) ProviderPresets.all.firstOrNull()?.id else null
        )
    }
    var selectedType by remember { mutableStateOf(existing?.provider?.type ?: ProviderType.OPENAI_COMPAT) }
    var name by remember { mutableStateOf(existing?.provider?.name ?: "") }
    var baseUrl by remember { mutableStateOf(existing?.provider?.baseUrl ?: "https://openrouter.ai/api/v1") }
    var apiKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    var initialModelId by remember { mutableStateOf("") }
    var enabled by remember { mutableStateOf(existing?.provider?.enabled ?: true) }

    val selectedPreset = remember(selectedPresetId) {
        ProviderPresets.all.firstOrNull { it.id == selectedPresetId }
    }
    val isNvidiaCloud = remember(baseUrl) { ProviderPresets.isNvidiaCloudUrl(baseUrl) }
    val nvidiaKeyInvalid = isNvidiaCloud && apiKey.isNotBlank() && !apiKey.trim().startsWith("nvapi-")
    val urlStatus = remember(baseUrl) { ProviderUrlValidator.validateBaseUrl(baseUrl) }
    val semantic = LocalSemanticColors.current
    val canSave = name.isNotBlank() &&
        !nvidiaKeyInvalid &&
        urlStatus != UrlValidationStatus.INVALID_URL &&
        urlStatus != UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Text(
                text = if (existing == null) strings.addProviderBtn else "${strings.editBtn}: ${existing.provider.name}"
            )
        },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (existing == null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        ProviderPresets.all.forEach { preset ->
                            FilterChip(
                                selected = selectedPresetId == preset.id ||
                                    (baseUrl == preset.defaultBaseUrl && selectedType == preset.type),
                                onClick = {
                                    selectedPresetId = preset.id
                                    selectedType = preset.type
                                    if (name.isBlank() || ProviderPresets.all.any { it.displayName == name || it.displayNameAr == name }) {
                                        name = if (language == AppLanguage.AR) preset.displayNameAr else preset.displayName
                                    }
                                    baseUrl = preset.defaultBaseUrl
                                    if (preset.defaultModelId.isNotBlank()) {
                                        initialModelId = preset.defaultModelId
                                    }
                                },
                                label = { Text(preset.displayName, maxLines = 1) }
                            )
                        }
                    }
                }

                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it },
                    label = { Text(strings.providerNameLabel) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_name_input")
                )

                OutlinedTextField(
                    value = baseUrl,
                    onValueChange = { baseUrl = it },
                    label = { Text(strings.baseUrlLabel) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_url_input")
                )

                when (urlStatus) {
                    UrlValidationStatus.LOCAL_CLEARTEXT_WARNING -> {
                        Surface(
                            color = semantic.warning.copy(alpha = 0.14f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.WarningAmber,
                                    contentDescription = strings.cleartextWarningText,
                                    tint = semantic.warning,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = strings.cleartextWarningText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = semantic.warning
                                )
                            }
                        }
                    }
                    UrlValidationStatus.PUBLIC_CLEARTEXT_BLOCKED -> {
                        Surface(
                            color = semantic.danger.copy(alpha = 0.14f),
                            shape = MaterialTheme.shapes.small,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                modifier = Modifier.padding(10.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.WarningAmber,
                                    contentDescription = strings.cleartextBlockedText,
                                    tint = semantic.danger,
                                    modifier = Modifier.size(18.dp)
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(
                                    text = strings.cleartextBlockedText,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = semantic.danger
                                )
                            }
                        }
                    }
                    else -> Unit
                }

                if (isNvidiaCloud) {
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                        shape = MaterialTheme.shapes.small,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = strings.nvidiaKeyPrefixHint,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurface,
                            modifier = Modifier.padding(10.dp)
                        )
                    }
                }

                OutlinedTextField(
                    value = apiKey,
                    onValueChange = { apiKey = it },
                    isError = nvidiaKeyInvalid,
                    label = {
                        Text(
                            if (selectedPreset?.requiresApiKey == false) {
                                "${strings.apiKeyLabel} (Optional for local)"
                            } else {
                                strings.apiKeyLabel
                            }
                        )
                    },
                    placeholder = if (existing?.hasKey == true) {
                        { Text("${strings.apiKeySavedHint} (${existing.maskedKey ?: "••••"})") }
                    } else null,
                    supportingText = if (nvidiaKeyInvalid) {
                        { Text(strings.nvidiaKeyPrefixHint, color = semantic.danger) }
                    } else null,
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = strings.apiKeyLabel
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("provider_key_input")
                )

                if (existing == null) {
                    OutlinedTextField(
                        value = initialModelId,
                        onValueChange = { initialModelId = it },
                        label = { Text(strings.initialModelLabel) },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("provider_initial_model_input")
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(text = strings.enabledLabel, style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = enabled, onCheckedChange = { enabled = it })
                }
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    onSave(
                        existing?.provider?.id,
                        selectedType,
                        name,
                        baseUrl,
                        apiKey.ifBlank { null },
                        enabled,
                        initialModelId.ifBlank { null }
                    )
                    onDismiss()
                },
                modifier = Modifier.testTag("save_provider_btn")
            ) {
                Text(strings.saveBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.cancelBtn)
            }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun ModelManagerDialog(
    strings: AppStrings,
    providerDetails: ProviderWithDetails,
    defaultModel: ModelSelection,
    utilityModel: ModelSelection,
    onDismiss: () -> Unit,
    onFetchModels: () -> Unit,
    onSaveModel: (String, ProviderCapabilities, Double, Double) -> Unit,
    onDeleteModel: (String) -> Unit,
    onSetDefault: (String) -> Unit,
    onSetUtility: (String) -> Unit,
    onProbeModel: (String, Boolean) -> Unit = { _, _ -> }
) {
    var manualModelId by remember { mutableStateOf("") }
    var editingModel by remember { mutableStateOf<ModelWithCapabilities?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${strings.modelsBtn}: ${providerDetails.provider.name}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (providerDetails.provider.type != ProviderType.VIDEO_ENDPOINT) {
                    OutlinedButton(
                        onClick = onFetchModels,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("fetch_models_btn")
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.CloudDownload,
                            contentDescription = strings.fetchModelsBtn,
                            modifier = Modifier.size(18.dp)
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(strings.fetchModelsBtn)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    OutlinedTextField(
                        value = manualModelId,
                        onValueChange = { manualModelId = it },
                        label = { Text(strings.addModelBtn) },
                        singleLine = true,
                        modifier = Modifier
                            .weight(1f)
                            .testTag("manual_model_input")
                    )
                    IconButton(
                        onClick = {
                            if (manualModelId.isNotBlank()) {
                                onSaveModel(manualModelId.trim(), ProviderCapabilities(), 0.0, 0.0)
                                manualModelId = ""
                            }
                        },
                        modifier = Modifier.testTag("add_manual_model_btn")
                    ) {
                        Icon(imageVector = Icons.Outlined.Add, contentDescription = strings.addModelBtn)
                    }
                }

                HorizontalDivider()

                providerDetails.models.forEach { item ->
                    val isDefault = defaultModel.providerId == providerDetails.provider.id &&
                        defaultModel.modelId == item.entity.modelId
                    val isUtility = utilityModel.providerId == providerDetails.provider.id &&
                        utilityModel.modelId == item.entity.modelId

                    Card(
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Column(modifier = Modifier.padding(10.dp)) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = item.entity.modelId,
                                    style = MaterialTheme.typography.labelLarge,
                                    modifier = Modifier.weight(1f)
                                )
                                IconButton(onClick = { onDeleteModel(item.entity.id) }) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = strings.deleteBtn,
                                        modifier = Modifier.size(18.dp)
                                    )
                                }
                            }
                            val isEstimated = !item.capabilities.pricingVerified &&
                                (item.entity.inputPricePer1M > 0.0 || item.entity.outputPricePer1M > 0.0)
                            val pricingLabel = when {
                                item.entity.inputPricePer1M > 0.0 || item.entity.outputPricePer1M > 0.0 -> {
                                    "In $${item.entity.inputPricePer1M}/1M | Out $${item.entity.outputPricePer1M}/1M"
                                }
                                item.capabilities.pricingVerified -> "Free / Local ($0 verified)"
                                else -> "Unpriced ($0.00 unverified)"
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "Ctx: ${item.capabilities.contextWindow} | $pricingLabel",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier.weight(1f, fill = false)
                                )
                                if (isEstimated) {
                                    Surface(
                                        color = LocalSemanticColors.current.warning.copy(alpha = 0.16f),
                                        shape = MaterialTheme.shapes.small,
                                        modifier = Modifier.testTag("estimated_price_badge_${item.entity.modelId}")
                                    ) {
                                        Text(
                                            text = strings.estimatedPricingBadge,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = LocalSemanticColors.current.warning,
                                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                        )
                                    }
                                }
                            }
                            item.capabilities.probeSummary?.let { summary ->
                                Spacer(modifier = Modifier.height(2.dp))
                                Text(
                                    text = "Probed: $summary",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            Spacer(modifier = Modifier.height(6.dp))
                            FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = isDefault,
                                    onClick = { onSetDefault(item.entity.modelId) },
                                    leadingIcon = if (isDefault) {
                                        { Icon(Icons.Outlined.Check, null, Modifier.size(16.dp)) }
                                    } else null,
                                    label = { Text(strings.setDefaultBtn) }
                                )
                                FilterChip(
                                    selected = isUtility,
                                    onClick = { onSetUtility(item.entity.modelId) },
                                    leadingIcon = if (isUtility) {
                                        { Icon(Icons.Outlined.Check, null, Modifier.size(16.dp)) }
                                    } else null,
                                    label = { Text(strings.setUtilityBtn) }
                                )
                                if (providerDetails.provider.type != ProviderType.VIDEO_ENDPOINT) {
                                    TextButton(
                                        onClick = { onProbeModel(item.entity.modelId, false) },
                                        modifier = Modifier.testTag("probe_model_btn_${item.entity.modelId}")
                                    ) {
                                        Text("Probe")
                                    }
                                    TextButton(
                                        onClick = { onProbeModel(item.entity.modelId, true) },
                                        modifier = Modifier.testTag("probe_vision_btn_${item.entity.modelId}")
                                    ) {
                                        Text(strings.probeWithVisionBtn)
                                    }
                                }
                                TextButton(onClick = { editingModel = item }) {
                                    Text(strings.editBtn)
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.closeBtn)
            }
        }
    )

    editingModel?.let { target ->
        CapabilityEditorDialog(
            model = target,
            strings = strings,
            onDismiss = { editingModel = null },
            onSave = { caps, inPrice, outPrice ->
                onSaveModel(target.entity.modelId, caps, inPrice, outPrice)
                editingModel = null
            }
        )
    }
}

@Composable
private fun CapabilityEditorDialog(
    model: ModelWithCapabilities,
    strings: AppStrings,
    onDismiss: () -> Unit,
    onSave: (ProviderCapabilities, Double, Double) -> Unit
) {
    var caps by remember { mutableStateOf(model.capabilities) }
    var contextText by remember { mutableStateOf(model.capabilities.contextWindow.toString()) }
    var inPriceText by remember { mutableStateOf(model.entity.inputPricePer1M.toString()) }
    var outPriceText by remember { mutableStateOf(model.entity.outputPricePer1M.toString()) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(model.entity.modelId) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CapabilityToggle("Streaming", caps.streaming) { caps = caps.copy(streaming = it) }
                CapabilityToggle("Tool Calling", caps.toolCalling) { caps = caps.copy(toolCalling = it) }
                CapabilityToggle("Vision", caps.vision) { caps = caps.copy(vision = it) }
                CapabilityToggle("Native Web Search", caps.nativeWebSearch) { caps = caps.copy(nativeWebSearch = it) }
                CapabilityToggle("Native Code Exec", caps.nativeCodeExecution) { caps = caps.copy(nativeCodeExecution = it) }
                CapabilityToggle("JSON Mode", caps.jsonMode) { caps = caps.copy(jsonMode = it) }
                CapabilityToggle("Video Generation", caps.videoGeneration) { caps = caps.copy(videoGeneration = it) }
                CapabilityToggle("Verified Free / Local ($0)", caps.pricingVerified) {
                    caps = caps.copy(pricingVerified = it)
                }

                OutlinedTextField(
                    value = contextText,
                    onValueChange = { contextText = it },
                    label = { Text("Context Window") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    singleLine = true
                )
                OutlinedTextField(
                    value = inPriceText,
                    onValueChange = { inPriceText = it },
                    label = { Text("Input USD / 1M (max 500)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
                OutlinedTextField(
                    value = outPriceText,
                    onValueChange = { outPriceText = it },
                    label = { Text("Output USD / 1M (max 500)") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Decimal),
                    singleLine = true
                )
            }
        },
        confirmButton = {
            Button(onClick = {
                val safeIn = (inPriceText.toDoubleOrNull() ?: 0.0).coerceIn(0.0, 500.0)
                val safeOut = (outPriceText.toDoubleOrNull() ?: 0.0).coerceIn(0.0, 500.0)
                val updatedCaps = caps.copy(
                    contextWindow = contextText.toIntOrNull()?.coerceAtLeast(1024) ?: caps.contextWindow,
                    pricingVerified = caps.pricingVerified || safeIn > 0.0 || safeOut > 0.0
                )
                onSave(
                    updatedCaps,
                    safeIn,
                    safeOut
                )
            }) {
                Text(strings.saveBtn)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancelBtn) }
        }
    )
}

@Composable
private fun CapabilityToggle(
    label: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium)
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
fun ProviderKeyPoolDialog(
    strings: AppStrings,
    providerDetails: ProviderWithDetails,
    onDismiss: () -> Unit,
    onAddKey: (label: String, plainKey: String) -> Unit,
    onToggleKey: (keyId: String, enabled: Boolean) -> Unit,
    onDeleteKey: (keyId: String) -> Unit
) {
    var keyLabel by remember { mutableStateOf("") }
    var plainKey by remember { mutableStateOf("") }
    var showKey by remember { mutableStateOf(false) }
    val isNvidiaCloud = remember(providerDetails.provider.baseUrl) {
        ProviderPresets.isNvidiaCloudUrl(providerDetails.provider.baseUrl)
    }
    val nvidiaInvalid = isNvidiaCloud && plainKey.isNotBlank() && !plainKey.trim().startsWith("nvapi-")
    val semantic = LocalSemanticColors.current

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("${strings.keyPoolDialogTitle}: ${providerDetails.provider.name}") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                OutlinedTextField(
                    value = keyLabel,
                    onValueChange = { keyLabel = it },
                    label = { Text(strings.keyLabelInputLabel) },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("key_pool_label_input")
                )
                OutlinedTextField(
                    value = plainKey,
                    onValueChange = { plainKey = it },
                    isError = nvidiaInvalid,
                    label = { Text(strings.apiKeyLabel) },
                    supportingText = if (nvidiaInvalid) {
                        { Text(strings.nvidiaKeyPrefixHint, color = semantic.danger) }
                    } else null,
                    singleLine = true,
                    visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                    trailingIcon = {
                        IconButton(onClick = { showKey = !showKey }) {
                            Icon(
                                imageVector = if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                                contentDescription = strings.apiKeyLabel
                            )
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("key_pool_secret_input")
                )
                Button(
                    enabled = plainKey.isNotBlank() && !nvidiaInvalid,
                    onClick = {
                        onAddKey(keyLabel.trim().ifBlank { "Backup" }, plainKey.trim())
                        keyLabel = ""
                        plainKey = ""
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("key_pool_add_button")
                ) {
                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.addKeyToPoolBtn)
                }

                HorizontalDivider()

                if (providerDetails.keyPool.isEmpty()) {
                    Text(
                        text = strings.noProvidersSubtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                } else {
                    providerDetails.keyPool.forEach { entry ->
                        val statusColor = when (entry.status) {
                            com.example.data.security.ProviderKeyStatus.VALID -> semantic.healthy
                            com.example.data.security.ProviderKeyStatus.RATE_LIMITED -> semantic.warning
                            com.example.data.security.ProviderKeyStatus.INVALID,
                            com.example.data.security.ProviderKeyStatus.QUOTA_EXHAUSTED -> semantic.danger
                        }
                        Card(
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("key_pool_item_${entry.keyId}")
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "${entry.label} (${entry.maskedPreview})",
                                        style = MaterialTheme.typography.labelLarge
                                    )
                                    Text(
                                        text = entry.status.name,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = statusColor
                                    )
                                }
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Switch(
                                        checked = entry.enabled,
                                        onCheckedChange = { onToggleKey(entry.keyId, it) },
                                        modifier = Modifier.testTag("key_pool_toggle_${entry.keyId}")
                                    )
                                    IconButton(
                                        onClick = { onDeleteKey(entry.keyId) },
                                        modifier = Modifier.testTag("key_pool_delete_${entry.keyId}")
                                    ) {
                                        Icon(
                                            imageVector = Icons.Outlined.Delete,
                                            contentDescription = strings.deleteBtn
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) {
                Text(strings.closeBtn)
            }
        }
    )
}
