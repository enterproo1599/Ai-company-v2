package com.example.ui.screens

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.Chat
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Key
import androidx.compose.material.icons.outlined.Language
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.NetworkCheck
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SettingsBrightness
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.security.UrlValidationStatus
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.repository.ProviderHealthStatus
import com.example.domain.repository.ProviderWithDetails
import com.example.ui.SettingsContentData
import com.example.ui.components.ScreenUiState
import com.example.ui.components.StateScaffold
import com.example.ui.theme.AppStrings
import com.example.ui.theme.LocalSemanticColors
import kotlinx.coroutines.flow.Flow
import java.util.Locale

import android.content.Context
import android.net.Uri
import com.example.data.tools.SearchProviderKind

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    strings: AppStrings,
    state: ScreenUiState<SettingsContentData>,
    dashboardState: ProviderDashboardState,
    events: Flow<String>,
    onLanguageChange: (AppLanguage) -> Unit,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onSaveProvider: (String?, ProviderType, String, String, String?, Boolean, String?) -> Unit,
    onDeleteProvider: (String) -> Unit,
    onToggleProviderEnabled: (String, Boolean) -> Unit,
    onTestConnection: (String) -> Unit,
    onFetchModels: (String) -> Unit,
    onSaveModel: (String, String, ProviderCapabilities, Double, Double) -> Unit,
    onDeleteModel: (String) -> Unit,
    onSetDefaultModel: (String, String) -> Unit,
    onSetUtilityModel: (String, String) -> Unit,
    onOpenPlayground: () -> Unit,
    onRetry: () -> Unit,
    onProbeModel: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onSaveSearchSettings: (SearchProviderKind, String?) -> Unit = { _, _ -> },
    onToggleAllowPrivateUrls: (Boolean) -> Unit = {},
    onUploadKnowledgeUri: (Context, Uri) -> Unit = { _, _ -> },
    onDeleteKnowledgeDoc: (String) -> Unit = {},
    onSearchKnowledge: (String) -> Unit = {},
    onSaveLimits: (com.example.domain.models.CompanyLimitsConfig) -> Unit = {},
    onToggleCompanyPaused: (Boolean) -> Unit = {},
    onToggleBiometric: (Boolean) -> Unit = {},
    onOpenAuditDashboard: () -> Unit = {},
    onExportZip: (Context, Uri, String?) -> Unit = { _, _, _ -> },
    onImportZip: (Context, Uri, String?) -> Unit = { _, _, _ -> },
    onShowSettingsMessage: (String) -> Unit = {},
    onOpenRouting: () -> Unit = {},
    termuxSetupCommands: String = "",
    onToggleHermesSetting: (String, Boolean) -> Unit = { _, _ -> },
    onOpenOperations: () -> Unit = {},
    onOpenSkills: () -> Unit = {},
    onOpenAutomations: () -> Unit = {},
    onMountPhoneFolder: (Uri, String?, Boolean) -> Unit = { _, _, _ -> },
    onUnmountPhoneFolder: (String) -> Unit = {},
    onSaveMcpServer: (String, String, String, String?) -> Unit = { _, _, _, _ -> },
    onSyncMcpServer: (String) -> Unit = {},
    onToggleMcpServer: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteMcpServer: (String) -> Unit = {},
    onSaveTermuxSettings: (String, String, String, String?, Boolean) -> Unit = { _, _, _, _, _ -> },
    onTestTermuxBridge: () -> Unit = {},
    onSaveTelegramSettings: (Boolean, String, String?) -> Unit = { _, _, _ -> },
    onTestTelegram: () -> Unit = {},
    onPollTelegram: () -> Unit = {},
    onOpenTerminal: () -> Unit = {},
    onAddProviderKey: (String, String, String) -> Unit = { _, _, _ -> },
    onToggleProviderKey: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onDeleteProviderKey: (String, String) -> Unit = { _, _ -> }
) {
    val snackbarHostState = remember { SnackbarHostState() }
    LaunchedEffect(events) {
        events.collect { msg ->
            snackbarHostState.showSnackbar(msg)
        }
    }

    var showAddEditDialog by remember { mutableStateOf(false) }
    var editingProvider by remember { mutableStateOf<ProviderWithDetails?>(null) }
    var managingModelsForId by remember { mutableStateOf<String?>(null) }
    var managingKeysForId by remember { mutableStateOf<String?>(null) }

    StateScaffold(
        state = state,
        emptyIcon = Icons.Outlined.Settings,
        loadingLabel = strings.loadingLabel,
        errorTitle = strings.errorDefaultTitle,
        retryLabel = strings.retryLabel,
        onRetry = onRetry,
        modifier = Modifier
            .fillMaxSize()
            .testTag("screen_settings")
    ) { data ->
        val semanticColors = LocalSemanticColors.current

        Box(modifier = Modifier.fillMaxSize()) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .widthIn(max = 680.dp),
                    verticalArrangement = Arrangement.spacedBy(16.dp)
                ) {
                    Text(
                        text = strings.settingsTitle,
                        style = MaterialTheme.typography.headlineSmall
                    )

                    // Centralized Provider & Multi-Key Dashboard Header
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.Key,
                                    contentDescription = strings.settingsVaultTitle,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = strings.settingsVaultTitle,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = strings.settingsVaultSubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }

                            // Summary metrics row
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                SummaryPill(
                                    label = strings.totalTokensLabel,
                                    value = if (dashboardState.totalTokens >= 1_000) {
                                        String.format(Locale.US, "%.1fk", dashboardState.totalTokens / 1000.0)
                                    } else {
                                        "${dashboardState.totalTokens}"
                                    }
                                )
                                SummaryPill(
                                    label = strings.totalSpendLabel,
                                    value = "$" + String.format(Locale.US, "%.4f", dashboardState.totalSpendUsd)
                                )
                                SummaryPill(
                                    label = strings.defaultModelLabel,
                                    value = dashboardState.defaultModel.modelId ?: "—"
                                )
                                SummaryPill(
                                    label = strings.utilityModelLabel,
                                    value = dashboardState.utilityModel.modelId ?: "—"
                                )
                            }

                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Button(
                                    onClick = {
                                        editingProvider = null
                                        showAddEditDialog = true
                                    },
                                    modifier = Modifier.testTag("add_provider_button")
                                ) {
                                    Icon(Icons.Outlined.Add, null, Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(strings.addProviderBtn)
                                }
                                OutlinedButton(
                                    onClick = onOpenPlayground,
                                    modifier = Modifier.testTag("open_playground_button")
                                ) {
                                    Icon(Icons.Outlined.Chat, null, Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(strings.openPlaygroundBtn)
                                }
                                OutlinedButton(
                                    onClick = onOpenRouting,
                                    modifier = Modifier.testTag("open_routing_button")
                                ) {
                                    Icon(Icons.Outlined.Route, null, Modifier.size(18.dp))
                                    Spacer(modifier = Modifier.width(6.dp))
                                    Text(strings.routingHealthBtn)
                                }
                            }
                        }
                    }

                    // Provider cards with live status indicators
                    if (dashboardState.providers.isEmpty()) {
                        Card(
                            shape = MaterialTheme.shapes.medium,
                            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant)
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally
                            ) {
                                Text(
                                    text = strings.noProvidersTitle,
                                    style = MaterialTheme.typography.titleSmall
                                )
                                Spacer(modifier = Modifier.height(4.dp))
                                Text(
                                    text = strings.noProvidersSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    } else {
                        dashboardState.providers.forEach { item ->
                            ProviderStatusCard(
                                item = item,
                                strings = strings,
                                onToggleEnabled = { onToggleProviderEnabled(item.provider.id, it) },
                                onTestConnection = { onTestConnection(item.provider.id) },
                                onManageModels = { managingModelsForId = item.provider.id },
                                onManageKeys = { managingKeysForId = item.provider.id },
                                onEdit = {
                                    editingProvider = item
                                    showAddEditDialog = true
                                },
                                onDelete = { onDeleteProvider(item.provider.id) }
                            )
                        }
                    }

                    SearchAndKnowledgeSettingsSection(
                        strings = strings,
                        searchKind = dashboardState.toolsState.searchKind,
                        searchKeyMask = dashboardState.toolsState.searchKeyMask,
                        allowPrivateUrls = dashboardState.toolsState.allowPrivateUrls,
                        knowledgeDocs = dashboardState.toolsState.knowledgeDocs,
                        kbSearchResults = dashboardState.toolsState.kbSearchResults,
                        onSaveSearchSettings = onSaveSearchSettings,
                        onToggleAllowPrivateUrls = onToggleAllowPrivateUrls,
                        onUploadKnowledgeUri = onUploadKnowledgeUri,
                        onDeleteKnowledgeDoc = onDeleteKnowledgeDoc,
                        onSearchKnowledge = onSearchKnowledge
                    )

                    LimitsAndPauseSection(
                        strings = strings,
                        limits = dashboardState.limitsConfig,
                        onSaveLimits = onSaveLimits,
                        onToggleCompanyPaused = onToggleCompanyPaused
                    )

                    SecurityAuditPortabilitySection(
                        strings = strings,
                        biometricEnabled = dashboardState.limitsConfig.biometricLockEnabled,
                        onToggleBiometric = onToggleBiometric,
                        onOpenAuditDashboard = onOpenAuditDashboard,
                        onExportZip = onExportZip,
                        onImportZip = onImportZip,
                        onShowMessage = onShowSettingsMessage
                    )

                    HermesSettingsSection(
                        strings = strings,
                        hermesState = dashboardState.hermesState,
                        termuxSetupCommands = termuxSetupCommands,
                        onToggleSetting = onToggleHermesSetting,
                        onOpenOperations = onOpenOperations,
                        onOpenSkills = onOpenSkills,
                        onOpenAutomations = onOpenAutomations,
                        onMountFolder = onMountPhoneFolder,
                        onUnmountFolder = onUnmountPhoneFolder,
                        onSaveMcpServer = onSaveMcpServer,
                        onSyncMcpServer = onSyncMcpServer,
                        onToggleMcpServer = onToggleMcpServer,
                        onDeleteMcpServer = onDeleteMcpServer,
                        onSaveTermuxSettings = onSaveTermuxSettings,
                        onTestTermuxBridge = onTestTermuxBridge,
                        onSaveTelegramSettings = onSaveTelegramSettings,
                        onTestTelegram = onTestTelegram,
                        onPollTelegram = onPollTelegram,
                        onShowMessage = onShowSettingsMessage,
                        onOpenTerminal = onOpenTerminal
                    )

                    // Language & RTL Selector
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Icon(
                                    imageVector = Icons.Outlined.Language,
                                    contentDescription = strings.settingsLanguageTitle,
                                    tint = MaterialTheme.colorScheme.primary
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = strings.settingsLanguageTitle,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = strings.settingsLanguageSubtitle,
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Spacer(modifier = Modifier.height(12.dp))
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                FilterChip(
                                    selected = data.language == AppLanguage.AR,
                                    onClick = { onLanguageChange(AppLanguage.AR) },
                                    label = { Text(strings.languageArabic) },
                                    modifier = Modifier.testTag("lang_chip_ar")
                                )
                                FilterChip(
                                    selected = data.language == AppLanguage.EN,
                                    onClick = { onLanguageChange(AppLanguage.EN) },
                                    label = { Text(strings.languageEnglish) },
                                    modifier = Modifier.testTag("lang_chip_en")
                                )
                            }
                        }
                    }

                    // Theme Selector
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Column(modifier = Modifier.padding(16.dp)) {
                            Text(
                                text = strings.settingsThemeTitle,
                                style = MaterialTheme.typography.titleMedium
                            )
                            Spacer(modifier = Modifier.height(12.dp))
                            val themeOptions = listOf(
                                Triple(AppThemeMode.DARK, strings.settingsThemeDark, Icons.Outlined.DarkMode),
                                Triple(AppThemeMode.LIGHT, strings.settingsThemeLight, Icons.Outlined.LightMode),
                                Triple(AppThemeMode.SYSTEM, strings.settingsThemeSystem, Icons.Outlined.SettingsBrightness)
                            )
                            SingleChoiceSegmentedButtonRow(modifier = Modifier.fillMaxWidth()) {
                                themeOptions.forEachIndexed { index, (mode, label, icon) ->
                                    SegmentedButton(
                                        selected = data.themeMode == mode,
                                        onClick = { onThemeModeChange(mode) },
                                        shape = SegmentedButtonDefaults.itemShape(index, themeOptions.size),
                                        icon = {
                                            Icon(
                                                imageVector = icon,
                                                contentDescription = label,
                                                modifier = Modifier.size(18.dp)
                                            )
                                        },
                                        modifier = Modifier.testTag("theme_btn_${mode.code}")
                                    ) {
                                        Text(text = label, maxLines = 1)
                                    }
                                }
                            }
                        }
                    }

                    // Room Persistence Health Card
                    Card(
                        shape = MaterialTheme.shapes.medium,
                        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Storage,
                                    contentDescription = strings.settingsDbStatusTitle,
                                    tint = MaterialTheme.colorScheme.secondary
                                )
                                Spacer(modifier = Modifier.width(12.dp))
                                Column {
                                    Text(
                                        text = strings.settingsDbStatusTitle,
                                        style = MaterialTheme.typography.titleMedium
                                    )
                                    Text(
                                        text = "${strings.settingsDbStatusOk} (${data.persistedSettingsCount})",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            Surface(
                                color = semanticColors.healthy.copy(alpha = 0.14f),
                                shape = MaterialTheme.shapes.small
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.CheckCircle,
                                        contentDescription = strings.settingsDbStatusOk,
                                        tint = semanticColors.healthy,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Spacer(modifier = Modifier.width(4.dp))
                                    Text(
                                        text = "OK",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = semanticColors.healthy
                                    )
                                }
                            }
                        }
                    }
                }

                Card(
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("settings_cockpit_controls_card"),
                    colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        val isAr = data.language == AppLanguage.AR
                        Text(
                            text = if (isAr) "إعدادات قمرة الوكيل (Agent Cockpit)" else "Agent Cockpit Controls",
                            style = MaterialTheme.typography.titleMedium
                        )
                        Text(
                            text = if (isAr) {
                                "وضع الأمان · حد الخطوات · وضع التعلم · نموذج التلخيص/الفرز · عتبة ضغط السياق · تيليجرام · افتراضيات بيئة التشغيل"
                            } else {
                                "Safety mode · Step budget · Learning mode · Summariser/Triage model · Context threshold · Telegram · Runtime defaults"
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = onOpenOperations,
                                modifier = Modifier.testTag("settings_open_runtime_btn")
                            ) {
                                Text(if (isAr) "التشغيل والأمان" else "Runtime & Safety")
                            }
                            OutlinedButton(
                                onClick = onOpenRouting,
                                modifier = Modifier.testTag("settings_open_routing_btn")
                            ) {
                                Text(if (isAr) "النماذج والتوجيه" else "Models & Routing")
                            }
                        }
                    }
                }
            }

            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }
    }

    if (showAddEditDialog) {
        ProviderEditorDialog(
            strings = strings,
            language = (state as? ScreenUiState.Content)?.data?.language ?: AppLanguage.AR,
            existing = editingProvider,
            onDismiss = { showAddEditDialog = false },
            onSave = onSaveProvider
        )
    }

    managingModelsForId?.let { targetId ->
        val current = dashboardState.providers.firstOrNull { it.provider.id == targetId }
        if (current != null) {
            ModelManagerDialog(
                strings = strings,
                providerDetails = current,
                defaultModel = dashboardState.defaultModel,
                utilityModel = dashboardState.utilityModel,
                onDismiss = { managingModelsForId = null },
                onFetchModels = { onFetchModels(targetId) },
                onSaveModel = { modelId, caps, inPrice, outPrice ->
                    onSaveModel(targetId, modelId, caps, inPrice, outPrice)
                },
                onDeleteModel = onDeleteModel,
                onSetDefault = { modelId -> onSetDefaultModel(targetId, modelId) },
                onSetUtility = { modelId -> onSetUtilityModel(targetId, modelId) },
                onProbeModel = { modelId, includeVision ->
                    onProbeModel(targetId, modelId, includeVision)
                }
            )
        }
    }

    managingKeysForId?.let { targetId ->
        val current = dashboardState.providers.firstOrNull { it.provider.id == targetId }
        if (current != null) {
            ProviderKeyPoolDialog(
                strings = strings,
                providerDetails = current,
                onDismiss = { managingKeysForId = null },
                onAddKey = { label, plainKey -> onAddProviderKey(targetId, label, plainKey) },
                onToggleKey = { keyId, enabled -> onToggleProviderKey(targetId, keyId, enabled) },
                onDeleteKey = { keyId -> onDeleteProviderKey(targetId, keyId) }
            )
        }
    }
}

@Composable
private fun SummaryPill(label: String, value: String) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = MaterialTheme.shapes.small
    ) {
        Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)) {
            Text(
                text = label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                text = value,
                style = MaterialTheme.typography.labelSmall,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ProviderStatusCard(
    item: ProviderWithDetails,
    strings: AppStrings,
    onToggleEnabled: (Boolean) -> Unit,
    onTestConnection: () -> Unit,
    onManageModels: () -> Unit,
    onManageKeys: () -> Unit,
    onEdit: () -> Unit,
    onDelete: () -> Unit
) {
    val semantic = LocalSemanticColors.current
    val (dotColor, statusText) = when (item.health.status) {
        ProviderHealthStatus.CONNECTED -> semantic.healthy to "Connected"
        ProviderHealthStatus.TESTING -> MaterialTheme.colorScheme.primary to "Testing..."
        ProviderHealthStatus.AUTH_ERROR -> semantic.danger to "Auth Error"
        ProviderHealthStatus.RATE_LIMITED -> semantic.warning to "Rate Limited"
        ProviderHealthStatus.ERROR -> semantic.danger to "Error"
        ProviderHealthStatus.DISABLED -> semantic.neutral to "Disabled"
        ProviderHealthStatus.PENDING_ADAPTER -> semantic.neutral to "Untested"
        ProviderHealthStatus.UNTESTED -> semantic.neutral to "Untested"
    }

    Card(
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("provider_card_${item.provider.id}")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Box(
                        modifier = Modifier
                            .size(10.dp)
                            .clip(CircleShape)
                            .background(dotColor)
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = item.provider.name,
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${item.provider.type.name} • ${item.provider.baseUrl}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Switch(
                    checked = item.provider.enabled,
                    onCheckedChange = onToggleEnabled
                )
            }

            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                StatusBadge(text = statusText, color = dotColor)
                val keyBadge = when {
                    item.keyPool.size > 1 -> {
                        val activeCount = item.keyPool.count { it.enabled && it.status == com.example.data.security.ProviderKeyStatus.VALID }
                        "Keys $activeCount/${item.keyPool.size} (${item.maskedKey ?: "••••"})"
                    }
                    item.hasKey -> "Key ${item.maskedKey ?: "••••"}"
                    else -> "No Key"
                }
                StatusBadge(
                    text = keyBadge,
                    color = if (item.hasKey) semantic.healthy else semantic.neutral
                )
                StatusBadge(
                    text = "${item.models.size} models",
                    color = MaterialTheme.colorScheme.primary
                )
                if (item.urlStatus == UrlValidationStatus.LOCAL_CLEARTEXT_WARNING) {
                    StatusBadge(text = "HTTP Local", color = semantic.warning)
                }
            }

            item.health.message?.let { msg ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (item.health.status == ProviderHealthStatus.ERROR || item.health.status == ProviderHealthStatus.AUTH_ERROR) {
                        Icon(
                            imageVector = Icons.Outlined.WarningAmber,
                            contentDescription = msg,
                            tint = semantic.danger,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                    }
                    Text(
                        text = msg,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                FlowRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    TextButton(
                        onClick = onTestConnection,
                        modifier = Modifier.testTag("test_connection_btn_${item.provider.id}")
                    ) {
                        Icon(Icons.Outlined.NetworkCheck, null, Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(strings.testConnectionBtn)
                    }
                    TextButton(
                        onClick = onManageModels,
                        modifier = Modifier.testTag("manage_models_btn_${item.provider.id}")
                    ) {
                        Icon(Icons.Outlined.Tune, null, Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(strings.modelsBtn)
                    }
                    TextButton(
                        onClick = onManageKeys,
                        modifier = Modifier.testTag("manage_keys_btn_${item.provider.id}")
                    ) {
                        Icon(Icons.Outlined.Key, null, Modifier.size(16.dp))
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(strings.manageKeysBtn)
                    }
                }
                Row {
                    IconButton(onClick = onEdit) {
                        Icon(Icons.Outlined.Edit, contentDescription = strings.editBtn)
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Outlined.Delete, contentDescription = strings.deleteBtn)
                    }
                }
            }
        }
    }
}

@Composable
private fun StatusBadge(text: String, color: Color) {
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = MaterialTheme.shapes.small
    ) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = color,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
        )
    }
}
