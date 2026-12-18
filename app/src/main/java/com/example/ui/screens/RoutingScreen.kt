package com.example.ui.screens

import androidx.activity.compose.BackHandler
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
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Clear
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Save
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.models.AppLanguage
import com.example.domain.models.CircuitStatus
import com.example.domain.models.RouteScopeKind
import com.example.domain.models.RoutingProfile
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun RoutingScreen(
    strings: AppStrings,
    language: AppLanguage,
    uiState: RoutingUiState,
    onSelectProfile: (RoutingProfile) -> Unit,
    onResetCircuit: (String) -> Unit,
    onResetAllCircuits: () -> Unit,
    onSaveRateLimit: (String, Int, Long) -> Unit,
    onClearOverride: (RouteScopeKind, String) -> Unit,
    onApplyDefaultToAll: (String, String) -> Unit,
    onResetAllOverrides: () -> Unit,
    onUndo: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler(onBack = onBack)
    val semantic = LocalSemanticColors.current

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.routingScreenTitle, style = MaterialTheme.typography.titleMedium) },
                navigationIcon = {
                    IconButton(onClick = onBack, modifier = Modifier.testTag("routing_back_btn")) {
                        Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = strings.backBtn)
                    }
                },
                actions = {
                    if (uiState.undoAction != null) {
                        TextButton(onClick = onUndo, modifier = Modifier.testTag("routing_undo_btn")) {
                            Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = null, modifier = Modifier.size(18.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(strings.undoLabel)
                        }
                    }
                }
            )
        }
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(rememberScrollState())
                .padding(16.dp)
                .testTag("screen_routing"),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .widthIn(max = 680.dp),
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // Routing Profile Card
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Outlined.Route, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                            Spacer(Modifier.width(8.dp))
                            Text(strings.routingProfileLabel, style = MaterialTheme.typography.titleMedium)
                        }
                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            RoutingProfile.entries.forEach { profile ->
                                FilterChip(
                                    selected = uiState.liveSnapshot.activeProfile == profile,
                                    onClick = { onSelectProfile(profile) },
                                    label = { Text(if (language == AppLanguage.AR) profile.labelAr else profile.labelEn) },
                                    modifier = Modifier.testTag("routing_screen_profile_${profile.id}")
                                )
                            }
                        }
                        val activeProf = uiState.liveSnapshot.activeProfile
                        Text(
                            text = if (language == AppLanguage.AR) activeProf.descAr else activeProf.descEn,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }

                // Circuit Breakers & Rate Limits Card
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(Icons.Outlined.Speed, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                                Spacer(Modifier.width(8.dp))
                                Text(strings.routingCircuitsAndRateTitle, style = MaterialTheme.typography.titleMedium)
                            }
                            if (uiState.liveSnapshot.circuitStates.isNotEmpty()) {
                                TextButton(onClick = onResetAllCircuits, modifier = Modifier.testTag("reset_all_circuits_btn")) {
                                    Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(strings.routingResetAllCircuitsBtn)
                                }
                            }
                        }

                        if (uiState.enabledLlmProviders.isEmpty()) {
                            Text(
                                text = strings.playgroundNoProviderHint,
                                style = MaterialTheme.typography.bodySmall,
                                color = semantic.warning
                            )
                        } else {
                            uiState.enabledLlmProviders.forEach { details ->
                                val prov = details.provider
                                val circuit = uiState.liveSnapshot.circuitStates[prov.id]
                                val status = circuit?.status ?: CircuitStatus.CLOSED
                                val statusColor = when (status) {
                                    CircuitStatus.CLOSED -> semantic.healthy
                                    CircuitStatus.HALF_OPEN -> semantic.warning
                                    CircuitStatus.OPEN -> semantic.danger
                                }
                                val load = uiState.loadSnapshots[prov.id]
                                val curConc = load?.maxConcurrent ?: 3
                                val curInterval = load?.minIntervalMs ?: 120L

                                var concText by remember(prov.id, curConc) { mutableStateOf(curConc.toString()) }
                                var intervalText by remember(prov.id, curInterval) { mutableStateOf(curInterval.toString()) }
                                LaunchedEffect(curConc, curInterval) {
                                    concText = curConc.toString()
                                    intervalText = curInterval.toString()
                                }

                                Card(
                                    colors = CardDefaults.cardColors(
                                        containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                                    ),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("circuit_card_${prov.id}")
                                ) {
                                    Column(
                                        modifier = Modifier.padding(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(8.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.SpaceBetween,
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            Column(modifier = Modifier.weight(1f)) {
                                                Text(
                                                    text = prov.name,
                                                    style = MaterialTheme.typography.titleSmall,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Text(
                                                    text = "In-flight: ${load?.activeInFlight ?: 0}/$curConc • 429s(1m): ${load?.recentRateLimitHits ?: 0}",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                                )
                                            }
                                            Surface(
                                                color = statusColor.copy(alpha = 0.16f),
                                                shape = MaterialTheme.shapes.small
                                            ) {
                                                Text(
                                                    text = status.name,
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = statusColor,
                                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                                )
                                            }
                                        }

                                        if (circuit != null && (circuit.consecutiveFailures > 0 || !circuit.lastError.isNullOrBlank())) {
                                            Text(
                                                text = "Failures: ${circuit.consecutiveFailures}" +
                                                    (circuit.lastError?.let { " • $it" } ?: ""),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = statusColor
                                            )
                                        }

                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                                            verticalAlignment = Alignment.CenterVertically
                                        ) {
                                            OutlinedTextField(
                                                value = concText,
                                                onValueChange = { concText = it.filter { ch -> ch.isDigit() } },
                                                label = { Text(strings.routingMaxConcurrentLabel) },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                modifier = Modifier.weight(1f)
                                            )
                                            OutlinedTextField(
                                                value = intervalText,
                                                onValueChange = { intervalText = it.filter { ch -> ch.isDigit() } },
                                                label = { Text(strings.routingMinIntervalLabel) },
                                                singleLine = true,
                                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                                modifier = Modifier.weight(1f)
                                            )
                                            IconButton(
                                                onClick = {
                                                    val c = concText.toIntOrNull() ?: 3
                                                    val iv = intervalText.toLongOrNull() ?: 120L
                                                    onSaveRateLimit(prov.id, c, iv)
                                                },
                                                modifier = Modifier.testTag("save_rate_limit_${prov.id}")
                                            ) {
                                                Icon(Icons.Outlined.Save, contentDescription = strings.saveBtn)
                                            }
                                        }

                                        if (status != CircuitStatus.CLOSED) {
                                            OutlinedButton(
                                                onClick = { onResetCircuit(prov.id) },
                                                modifier = Modifier.testTag("reset_circuit_${prov.id}")
                                            ) {
                                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                                Spacer(Modifier.width(4.dp))
                                                Text(strings.routingResetCircuitBtn)
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // Active Scope Overrides & Bulk Controls
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(strings.routingScopeOverridesTitle, style = MaterialTheme.typography.titleMedium)

                        val def = uiState.liveSnapshot.defaultRoute
                        val util = uiState.liveSnapshot.utilityRoute
                        Text(
                            text = "${strings.defaultModelLabel}: ${def?.let { "${uiState.liveSnapshot.defaultProviderName} / ${it.modelId}" } ?: "—"}",
                            style = MaterialTheme.typography.bodySmall
                        )
                        Text(
                            text = "${strings.utilityModelLabel}: ${util?.let { "${uiState.liveSnapshot.utilityProviderName} / ${it.modelId}" } ?: "—"}",
                            style = MaterialTheme.typography.bodySmall
                        )

                        FlowRow(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            if (def != null) {
                                Button(
                                    onClick = { onApplyDefaultToAll(def.providerId, def.modelId) },
                                    modifier = Modifier.testTag("routing_bulk_apply_default_btn")
                                ) {
                                    Text(strings.routingBulkApplyAllBtn)
                                }
                            }
                            if (uiState.liveSnapshot.overrides.isNotEmpty()) {
                                OutlinedButton(
                                    onClick = onResetAllOverrides,
                                    modifier = Modifier.testTag("routing_reset_overrides_btn")
                                ) {
                                    Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(strings.routingResetOverridesBtn)
                                }
                            }
                        }

                        if (uiState.liveSnapshot.overrides.isEmpty()) {
                            Text(
                                text = strings.routingNoOverridesHint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            uiState.liveSnapshot.overrides.forEach { ov ->
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(text = ov.label, style = MaterialTheme.typography.labelMedium)
                                        Text(
                                            text = "${ov.providerId} / ${ov.modelId}",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    IconButton(
                                        onClick = { onClearOverride(ov.kind, ov.scopeId) },
                                        modifier = Modifier.testTag("clear_override_${ov.kind.name}_${ov.scopeId}")
                                    ) {
                                        Icon(Icons.Outlined.Clear, contentDescription = strings.deleteBtn)
                                    }
                                }
                            }
                        }
                    }
                }

                // Routing Audit Log Card
                Card(colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Text(
                            text = if (language == AppLanguage.AR) "سجل أحداث التوجيه والتحويل" else "Routing & Failover Audit Log",
                            style = MaterialTheme.typography.titleMedium
                        )
                        if (uiState.recentRoutingAuditLogs.isEmpty()) {
                            Text(
                                text = if (language == AppLanguage.AR) "لا توجد أحداث توجيه أو تدوير مفاتيح مسجلة بعد." else "No route switches, key rotations, or failovers recorded yet.",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        } else {
                            uiState.recentRoutingAuditLogs.forEach { entry ->
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 2.dp)
                                ) {
                                    Text(
                                        text = entry.action,
                                        style = MaterialTheme.typography.labelMedium,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = entry.detail,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                Spacer(Modifier.height(16.dp))
            }
        }
    }
}
