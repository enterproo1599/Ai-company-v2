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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Undo
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.AppLanguage
import com.example.domain.models.CircuitStatus
import com.example.domain.models.ModelRoute
import com.example.domain.models.RouteScopeKind
import com.example.domain.models.RoutingProfile
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun QuickRouteSwitcherSheet(
    strings: AppStrings,
    language: AppLanguage,
    uiState: RoutingUiState,
    activeProjectId: String? = null,
    onDismiss: () -> Unit,
    onSelectProfile: (RoutingProfile) -> Unit,
    onSwitchRoute: (RouteScopeKind, String?, String, String) -> Unit,
    onBulkApplyAll: (String, String) -> Unit,
    onBulkApplyDept: (String, String, String) -> Unit,
    onResetOverrides: () -> Unit,
    onUndo: () -> Unit,
    onOpenRoutingScreen: () -> Unit
) {
    val semantic = LocalSemanticColors.current
    var targetScope by remember { mutableStateOf(RouteScopeKind.COMPANY_DEFAULT) }
    var selectedDeptId by remember(uiState.departments) {
        mutableStateOf(uiState.departments.firstOrNull()?.id)
    }
    var selectedEmpId by remember(uiState.activeEmployees) {
        mutableStateOf(uiState.activeEmployees.firstOrNull()?.id)
    }
    var selectedProjId by remember(activeProjectId, uiState.projects) {
        mutableStateOf(activeProjectId ?: uiState.projects.firstOrNull()?.id)
    }

    val currentTargetRoute: ModelRoute? = when (targetScope) {
        RouteScopeKind.COMPANY_DEFAULT -> uiState.liveSnapshot.defaultRoute
        RouteScopeKind.UTILITY -> uiState.liveSnapshot.utilityRoute
        RouteScopeKind.DEPARTMENT -> uiState.liveSnapshot.overrides.firstOrNull {
            it.kind == RouteScopeKind.DEPARTMENT && it.scopeId == selectedDeptId
        }?.let { ModelRoute(it.providerId, it.modelId) }
        RouteScopeKind.EMPLOYEE -> uiState.liveSnapshot.overrides.firstOrNull {
            it.kind == RouteScopeKind.EMPLOYEE && it.scopeId == selectedEmpId
        }?.let { ModelRoute(it.providerId, it.modelId) }
        RouteScopeKind.PROJECT -> uiState.liveSnapshot.overrides.firstOrNull {
            it.kind == RouteScopeKind.PROJECT && it.scopeId == selectedProjId
        }?.let { ModelRoute(it.providerId, it.modelId) }
        RouteScopeKind.TASK -> null
    }

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        modifier = Modifier.testTag("quick_route_switcher_sheet")
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp)
                .padding(bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.Route, contentDescription = null, tint = MaterialTheme.colorScheme.primary)
                    Column {
                        Text(strings.routingQuickSwitchTitle, style = MaterialTheme.typography.titleMedium)
                        Text(
                            text = uiState.liveSnapshot.defaultRoute?.let {
                                "${uiState.liveSnapshot.defaultProviderName} / ${it.modelId}"
                            } ?: strings.routingNoDefaultModel,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                OutlinedButton(
                    onClick = {
                        onDismiss()
                        onOpenRoutingScreen()
                    },
                    modifier = Modifier.testTag("quick_switch_open_health_btn")
                ) {
                    Icon(Icons.Outlined.Tune, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.routingHealthBtn, maxLines = 1)
                }
            }

            // Undo banner when an action is revertible
            uiState.undoAction?.let { undo ->
                Surface(
                    color = MaterialTheme.colorScheme.tertiaryContainer,
                    shape = MaterialTheme.shapes.small,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("quick_switch_undo_bar")
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 12.dp, vertical = 6.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = undo.description,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onTertiaryContainer,
                            modifier = Modifier.weight(1f),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(
                            onClick = onUndo,
                            modifier = Modifier.testTag("quick_switch_undo_btn")
                        ) {
                            Icon(Icons.AutoMirrored.Outlined.Undo, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text(strings.undoLabel)
                        }
                    }
                }
            }

            // Profile selector
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = strings.routingProfileLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    RoutingProfile.entries.forEach { profile ->
                        FilterChip(
                            selected = uiState.liveSnapshot.activeProfile == profile,
                            onClick = { onSelectProfile(profile) },
                            label = { Text(if (language == AppLanguage.AR) profile.labelAr else profile.labelEn) },
                            modifier = Modifier.testTag("profile_chip_${profile.id}")
                        )
                    }
                }
            }

            // Scope selector
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(
                    text = strings.routingScopeLabel,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val scopes = buildList {
                        add(RouteScopeKind.COMPANY_DEFAULT to strings.routingScopeDefault)
                        add(RouteScopeKind.UTILITY to strings.routingScopeUtility)
                        if (uiState.departments.isNotEmpty()) add(RouteScopeKind.DEPARTMENT to strings.routingScopeDepartment)
                        if (uiState.activeEmployees.isNotEmpty()) add(RouteScopeKind.EMPLOYEE to strings.routingScopeSpecialist)
                        if (uiState.projects.isNotEmpty()) add(RouteScopeKind.PROJECT to strings.routingScopeProject)
                    }
                    scopes.forEach { (scope, label) ->
                        FilterChip(
                            selected = targetScope == scope,
                            onClick = { targetScope = scope },
                            label = { Text(label) },
                            modifier = Modifier.testTag("scope_chip_${scope.name}")
                        )
                    }
                }

                // Target entity picker for scoped switches
                when (targetScope) {
                    RouteScopeKind.DEPARTMENT -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            uiState.departments.forEach { dept ->
                                FilterChip(
                                    selected = selectedDeptId == dept.id,
                                    onClick = { selectedDeptId = dept.id },
                                    label = { Text(if (language == AppLanguage.AR) dept.nameAr else dept.name) }
                                )
                            }
                        }
                    }
                    RouteScopeKind.EMPLOYEE -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            uiState.activeEmployees.forEach { emp ->
                                FilterChip(
                                    selected = selectedEmpId == emp.id,
                                    onClick = { selectedEmpId = emp.id },
                                    label = { Text(if (language == AppLanguage.AR) emp.nameAr else emp.name) }
                                )
                            }
                        }
                    }
                    RouteScopeKind.PROJECT -> {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState()),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            uiState.projects.forEach { proj ->
                                FilterChip(
                                    selected = selectedProjId == proj.id,
                                    onClick = { selectedProjId = proj.id },
                                    label = { Text(proj.title) }
                                )
                            }
                        }
                    }
                    else -> Unit
                }
            }

            HorizontalDivider()

            // Available models list
            if (uiState.enabledLlmProviders.isEmpty()) {
                Text(
                    text = strings.playgroundNoProviderHint,
                    style = MaterialTheme.typography.bodySmall,
                    color = semantic.warning
                )
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 280.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val flatModels = uiState.enabledLlmProviders.flatMap { prov ->
                        prov.models.map { model -> prov to model }
                    }
                    if (flatModels.isEmpty()) {
                        item {
                            Text(
                                text = strings.routingNoModelsHint,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    } else {
                        items(flatModels, key = { it.second.entity.id }) { (prov, model) ->
                            val route = ModelRoute(prov.provider.id, model.entity.modelId)
                            val isActive = currentTargetRoute == route
                            val circuit = uiState.liveSnapshot.circuitStates[prov.provider.id]
                            val isOpen = circuit?.status == CircuitStatus.OPEN
                            val isLocal = prov.urlStatus == UrlValidationStatus.LOCAL_CLEARTEXT_WARNING

                            Card(
                                onClick = {
                                    val scopeId = when (targetScope) {
                                        RouteScopeKind.DEPARTMENT -> selectedDeptId
                                        RouteScopeKind.EMPLOYEE -> selectedEmpId
                                        RouteScopeKind.PROJECT -> selectedProjId
                                        else -> null
                                    }
                                    onSwitchRoute(targetScope, scopeId, prov.provider.id, model.entity.modelId)
                                },
                                colors = CardDefaults.cardColors(
                                    containerColor = if (isActive) {
                                        MaterialTheme.colorScheme.primaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    }
                                ),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("quick_switch_model_${model.entity.modelId}")
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(12.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                        Text(
                                            text = model.entity.modelId,
                                            style = MaterialTheme.typography.titleSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        val priceText = if (isLocal || (model.entity.inputPricePer1M == 0.0 && model.entity.outputPricePer1M == 0.0 && model.capabilities.pricingVerified)) {
                                            "$0 Local/Free"
                                        } else {
                                            String.format(Locale.US, "$%.2f/$%.2f per 1M", model.entity.inputPricePer1M, model.entity.outputPricePer1M)
                                        }
                                        Text(
                                            text = "${prov.provider.name} • $priceText" +
                                                if (model.capabilities.toolCalling) " • Tools" else "",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                    Spacer(Modifier.width(8.dp))
                                    when {
                                        isOpen -> Icon(
                                            Icons.Outlined.ErrorOutline,
                                            contentDescription = "Circuit OPEN",
                                            tint = semantic.danger
                                        )
                                        isActive -> Icon(
                                            Icons.Outlined.CheckCircle,
                                            contentDescription = "Active",
                                            tint = semantic.healthy
                                        )
                                        else -> Icon(
                                            Icons.Outlined.Bolt,
                                            contentDescription = "Switch",
                                            tint = MaterialTheme.colorScheme.primary
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // Bulk Actions Row
            val refRoute = currentTargetRoute ?: uiState.liveSnapshot.defaultRoute
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
                modifier = Modifier.fillMaxWidth()
            ) {
                if (refRoute != null) {
                    Button(
                        onClick = { onBulkApplyAll(refRoute.providerId, refRoute.modelId) },
                        modifier = Modifier.testTag("bulk_apply_all_btn")
                    ) {
                        Icon(Icons.Outlined.Groups, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.routingBulkApplyAllBtn)
                    }
                    selectedDeptId?.let { deptId ->
                        OutlinedButton(
                            onClick = { onBulkApplyDept(deptId, refRoute.providerId, refRoute.modelId) },
                            modifier = Modifier.testTag("bulk_apply_dept_btn")
                        ) {
                            Text(strings.routingBulkApplyDeptBtn)
                        }
                    }
                }
                if (uiState.liveSnapshot.overrides.isNotEmpty()) {
                    OutlinedButton(
                        onClick = onResetOverrides,
                        modifier = Modifier.testTag("bulk_reset_overrides_btn")
                    ) {
                        Icon(Icons.Outlined.RestartAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(strings.routingResetOverridesBtn)
                    }
                }
            }
        }
    }
}
