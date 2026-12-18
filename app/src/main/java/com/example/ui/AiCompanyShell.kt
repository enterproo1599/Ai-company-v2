package com.example.ui

import android.content.Context
import android.net.Uri
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Apartment
import androidx.compose.material.icons.filled.FolderOpen
import androidx.compose.material.icons.filled.Groups
import androidx.compose.material.icons.filled.MonitorHeart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Terminal
import androidx.compose.material.icons.filled.ViewKanban
import androidx.compose.material.icons.outlined.Apartment
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.Groups
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.Route
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Terminal
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.ViewKanban
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import com.example.data.room.entity.DepartmentEntity
import com.example.data.room.entity.EmployeeEntity
import com.example.data.room.entity.EmployeeMemoryEntity
import com.example.domain.models.AppLanguage
import com.example.domain.models.AppThemeMode
import com.example.domain.models.EmployeeStatus
import com.example.domain.models.ProviderCapabilities
import com.example.domain.models.ProviderType
import com.example.domain.models.RiskLevel
import com.example.ui.components.ScreenUiState
import com.example.ui.navigation.AppDestination
import com.example.ui.screens.CommandScreen
import com.example.ui.screens.CommandContentData
import com.example.ui.screens.PlanReviewContentData
import com.example.ui.screens.CompanyContentData
import com.example.ui.screens.CompanyScreen
import com.example.ui.screens.DepartmentDetailScreen
import com.example.ui.screens.EmployeeDmScreen
import com.example.ui.screens.EmployeeDmUiState
import com.example.ui.screens.EmployeeProfileScreen
import com.example.ui.screens.FilesScreen
import com.example.ui.screens.FilesViewModel
import com.example.ui.screens.MeetingsScreen
import com.example.ui.screens.MeetingsUiState
import com.example.ui.screens.PlaygroundScreen
import com.example.ui.screens.PlaygroundUiState
import com.example.ui.screens.ProjectsTabScreen
import com.example.ui.screens.ProviderDashboardState
import com.example.ui.screens.SettingsScreen
import com.example.data.room.entity.ReviewEntity
import com.example.data.tools.SearchProviderKind
import com.example.domain.models.RouteScopeKind
import com.example.domain.models.RoutingProfile
import com.example.domain.repository.PendingAttachment
import com.example.ui.screens.DeliveryScreen
import com.example.ui.screens.QuickRouteSwitcherSheet
import com.example.ui.screens.RoutingBannerEvent
import com.example.ui.screens.RoutingScreen
import com.example.ui.screens.RoutingUiState
import com.example.ui.screens.TaskResultScreen
import com.example.ui.theme.LocalSemanticColors
import com.example.ui.theme.rememberAppStrings
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

private data class NavTabItem(
    val destination: AppDestination,
    val label: String,
    val selectedIcon: ImageVector,
    val unselectedIcon: ImageVector,
    val testTag: String
)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiCompanyShell(
    uiState: MainUiState,
    dashboardState: ProviderDashboardState = ProviderDashboardState(),
    settingsEvents: Flow<String> = emptyFlow(),
    playgroundState: PlaygroundUiState = PlaygroundUiState(),
    onLanguageChange: (AppLanguage) -> Unit,
    onThemeModeChange: (AppThemeMode) -> Unit,
    onRetrySettings: () -> Unit,
    onSaveProvider: (String?, ProviderType, String, String, String?, Boolean, String?) -> Unit = { _, _, _, _, _, _, _ -> },
    onDeleteProvider: (String) -> Unit = {},
    onToggleProviderEnabled: (String, Boolean) -> Unit = { _, _ -> },
    onAddProviderKey: (String, String, String) -> Unit = { _, _, _ -> },
    onToggleProviderKey: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onDeleteProviderKey: (String, String) -> Unit = { _, _ -> },
    onTestConnection: (String) -> Unit = {},
    onFetchModels: (String) -> Unit = {},
    onSaveModel: (String, String, ProviderCapabilities, Double, Double) -> Unit = { _, _, _, _, _ -> },
    onDeleteModel: (String) -> Unit = {},
    onSetDefaultModel: (String, String) -> Unit = { _, _ -> },
    onSetUtilityModel: (String, String) -> Unit = { _, _ -> },
    onProbeModel: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onSelectPlaygroundProvider: (String) -> Unit = {},
    onSelectPlaygroundModel: (String) -> Unit = {},
    onAttachPlaygroundImage: (Context, Uri) -> Unit = { _, _ -> },
    onClearPlaygroundAttachment: () -> Unit = {},
    onSendPlaygroundMessage: (String) -> Unit = {},
    onStopPlaygroundStreaming: () -> Unit = {},
    onClearPlaygroundHistory: () -> Unit = {},
    companyState: ScreenUiState<CompanyContentData> = ScreenUiState.Loading,
    companyEvents: Flow<String> = emptyFlow(),
    onRetryCompany: () -> Unit = {},
    onObserveEmployeeMemories: (String) -> Flow<List<EmployeeMemoryEntity>> = { emptyFlow() },
    onSaveEmployee: (
        EmployeeEntity?, String, String?, String, String, String, String, String,
        Int, List<String>, String, String, String, List<String>,
        String?, String?, String?, String?, Double, String, EmployeeStatus
    ) -> Unit = { _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _, _ -> },
    onSetEmployeeStatus: (String, EmployeeStatus) -> Unit = { _, _ -> },
    onMoveEmployee: (String, String, String?) -> Unit = { _, _, _ -> },
    onSaveDepartment: (DepartmentEntity) -> Unit = {},
    onMergeDepartments: (String, String) -> Unit = { _, _ -> },
    onSaveHandbook: (String) -> Unit = {},
    onResetHandbook: () -> Unit = {},
    dmState: EmployeeDmUiState = EmployeeDmUiState(),
    onOpenEmployeeDm: (String) -> Unit = {},
    onSendDmMessage: (String, AppLanguage) -> Unit = { _, _ -> },
    onStopDmStreaming: () -> Unit = {},
    onClearDmHistory: () -> Unit = {},
    onResumeDmCheckpoint: (AppLanguage, Boolean) -> Unit = { _, _ -> },
    onDismissDmApproval: () -> Unit = {},
    commandState: ScreenUiState<CommandContentData> = ScreenUiState.Loading,
    commandEvents: Flow<String> = emptyFlow(),
    onRetryCommand: () -> Unit = {},
    onSubmitCommandRequest: (String, AppLanguage, List<PendingAttachment>, String, String) -> Unit = { _, _, _, _, _ -> },
    onAnswerClarification: (Int, String) -> Unit = { _, _ -> },
    onSubmitClarifications: (String) -> Unit = {},
    onRunCommandRouting: (String) -> Unit = {},
    onSelectCommandProject: (String) -> Unit = {},
    planReviewState: ScreenUiState<PlanReviewContentData> = ScreenUiState.Loading,
    planReviewEvents: Flow<String> = emptyFlow(),
    onRetryPlanReview: () -> Unit = {},
    onSelectPlanProject: (String) -> Unit = {},
    onGeneratePlan: (String) -> Unit = {},
    onLockPlan: (String) -> Unit = {},
    onRejectPlan: (String, String) -> Unit = { _, _ -> },
    onToggleAutoApprove: (Boolean) -> Unit = {},
    onUpdateTask: (String, String, String, String, String, String, RiskLevel, String) -> Unit = { _, _, _, _, _, _, _, _ -> },
    onReorderTask: (String, String, Boolean) -> Unit = { _, _, _ -> },
    onSubmitChangeRequest: (String, String, String) -> Unit = { _, _, _ -> },
    onDecideChangeRequest: (String, Boolean) -> Unit = { _, _ -> },
    onStartExecution: (String) -> Unit = {},
    onPauseExecution: (String) -> Unit = {},
    onResumeExecution: (String) -> Unit = {},
    onStopExecution: (String) -> Unit = {},
    onUnblockTask: (String, String) -> Unit = { _, _ -> },
    onObserveTaskReviews: (String) -> Flow<List<ReviewEntity>> = { emptyFlow() },
    onSaveSearchSettings: (SearchProviderKind, String?) -> Unit = { _, _ -> },
    onToggleAllowPrivateUrls: (Boolean) -> Unit = {},
    onUploadKnowledgeUri: (Context, Uri) -> Unit = { _, _ -> },
    onDeleteKnowledgeDoc: (String) -> Unit = {},
    onSearchKnowledge: (String) -> Unit = {},
    filesViewModel: FilesViewModel? = null,
    execSummaryText: String? = null,
    onLoadExecSummary: (String) -> Unit = {},
    onRunFinalQa: (String) -> Unit = {},
    onDecideSignOff: (String, Boolean, String?) -> Unit = { _, _, _ -> },
    onArchiveProject: (String) -> Unit = {},
    onApproveBudget: (String, String) -> Unit = { _, _ -> },
    meetingsState: MeetingsUiState = MeetingsUiState(),
    meetingsEvents: Flow<String> = emptyFlow(),
    onSelectMeeting: (String) -> Unit = {},
    onSelectChannelDepartment: (String) -> Unit = {},
    onStartMeeting: (String, com.example.domain.models.MeetingType, String, List<String>) -> Unit = { _, _, _, _ -> },
    onInterjectInMeeting: (String, String) -> Unit = { _, _ -> },
    onConvertMeetingActionItems: (String) -> Unit = {},
    onSendChannelMessage: (String, String, String) -> Unit = { _, _, _ -> },
    auditState: com.example.ui.screens.AuditAndUsageUiState = com.example.ui.screens.AuditAndUsageUiState(),
    onSaveLimits: (com.example.domain.models.CompanyLimitsConfig) -> Unit = {},
    onToggleCompanyPaused: (Boolean) -> Unit = {},
    onToggleBiometric: (Boolean) -> Unit = {},
    onExportZip: (Context, Uri, String?) -> Unit = { _, _, _ -> },
    onImportZip: (Context, Uri, String?) -> Unit = { _, _, _ -> },
    onShowSettingsMessage: (String) -> Unit = {},
    onRunDemoProject: (AppLanguage, (String) -> Unit) -> Unit = { _, _ -> },
    routingState: RoutingUiState = RoutingUiState(),
    routingEvents: Flow<RoutingBannerEvent> = emptyFlow(),
    onSelectRoutingProfile: (RoutingProfile) -> Unit = {},
    onQuickSwitchRoute: (RouteScopeKind, String?, String, String) -> Unit = { _, _, _, _ -> },
    onBulkApplyAllRoutes: (String, String) -> Unit = { _, _ -> },
    onBulkApplyDeptRoutes: (String, String, String) -> Unit = { _, _, _ -> },
    onResetAllRouteOverrides: () -> Unit = {},
    onUndoRouteSwitch: () -> Unit = {},
    onResetCircuitBreaker: (String) -> Unit = {},
    onResetAllCircuits: () -> Unit = {},
    onSaveProviderRateLimit: (String, Int, Long) -> Unit = { _, _, _ -> },
    onClearScopeOverride: (RouteScopeKind, String) -> Unit = { _, _ -> },
    operationsState: com.example.ui.screens.OperationsUiState = com.example.ui.screens.OperationsUiState(),
    operationsEvents: Flow<String> = emptyFlow(),
    onSelectOperationCategory: (String) -> Unit = {},
    onOperationSearchChange: (String) -> Unit = {},
    onDecideApproval: (com.example.data.room.entity.ApprovalEntity, Boolean) -> Unit = { _, _ -> },
    onClearOperationsLog: () -> Unit = {},
    onAddCuratedMemory: (String, String) -> Unit = { _, _ -> },
    skillsState: com.example.ui.screens.SkillsUiState = com.example.ui.screens.SkillsUiState(),
    skillsEvents: Flow<String> = emptyFlow(),
    onSelectSkillCategory: (String) -> Unit = {},
    onSkillSearchChange: (String) -> Unit = {},
    onSaveSkill: (String, String, String, String) -> Unit = { _, _, _, _ -> },
    onToggleSkill: (String, Boolean) -> Unit = { _, _ -> },
    onDeleteSkill: (String) -> Unit = {},
    onImportSkillUri: (Context, Uri) -> Unit = { _, _ -> },
    onExportSkillsZipUri: (Context, Uri) -> Unit = { _, _ -> },
    automationsState: com.example.ui.screens.AutomationsUiState = com.example.ui.screens.AutomationsUiState(),
    automationsEvents: Flow<String> = emptyFlow(),
    onCreateAutomation: (String, String, String, Int, String, String?) -> Unit = { _, _, _, _, _, _ -> },
    onToggleAutomation: (String, Boolean) -> Unit = { _, _ -> },
    onRunAutomationNow: (String) -> Unit = {},
    onDeleteAutomation: (String) -> Unit = {},
    termuxSetupCommands: String = "",
    onToggleHermesSetting: (String, Boolean) -> Unit = { _, _ -> },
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
    terminalState: com.example.ui.screens.TerminalUiState = com.example.ui.screens.TerminalUiState(),
    terminalEvents: Flow<String> = emptyFlow(),
    onSelectTerminalMode: (com.example.domain.engine.TerminalMode) -> Unit = {},
    onTerminalCommandChange: (String) -> Unit = {},
    onTerminalWorkdirChange: (String) -> Unit = {},
    onTerminalInsertQuickCommand: (String) -> Unit = {},
    onTerminalEnableTermux: () -> Unit = {},
    onTerminalRunCommand: () -> Unit = {},
    onTerminalClearHistory: () -> Unit = {}
) {
    val strings = rememberAppStrings(uiState.language)
    val semanticColors = LocalSemanticColors.current
    val navController = rememberNavController()
    val snackbarHostState = remember { SnackbarHostState() }
    var showQuickRouteSheet by remember { mutableStateOf(false) }

    LaunchedEffect(routingEvents) {
        routingEvents.collect { ev ->
            val res = snackbarHostState.showSnackbar(
                message = ev.message,
                actionLabel = if (ev.canUndo) strings.undoLabel else null,
                duration = SnackbarDuration.Short
            )
            if (res == SnackbarResult.ActionPerformed && ev.canUndo) {
                onUndoRouteSwitch()
            }
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    val isSubScreen = currentDestination?.hasRoute(AppDestination.Playground::class) == true ||
        currentDestination?.hasRoute(AppDestination.DepartmentDetail::class) == true ||
        currentDestination?.hasRoute(AppDestination.EmployeeProfile::class) == true ||
        currentDestination?.hasRoute(AppDestination.EmployeeDm::class) == true ||
        currentDestination?.hasRoute(AppDestination.TaskResult::class) == true ||
        currentDestination?.hasRoute(AppDestination.Delivery::class) == true ||
        currentDestination?.hasRoute(AppDestination.AuditLog::class) == true ||
        currentDestination?.hasRoute(AppDestination.Routing::class) == true ||
        currentDestination?.hasRoute(AppDestination.Skills::class) == true ||
        currentDestination?.hasRoute(AppDestination.Automations::class) == true ||
        currentDestination?.hasRoute(AppDestination.Terminal::class) == true

    val tabs = listOf(
        NavTabItem(
            destination = AppDestination.Command,
            label = strings.tabCommand,
            selectedIcon = Icons.Filled.Terminal,
            unselectedIcon = Icons.Outlined.Terminal,
            testTag = "nav_command"
        ),
        NavTabItem(
            destination = AppDestination.Projects,
            label = strings.tabProjects,
            selectedIcon = Icons.Filled.ViewKanban,
            unselectedIcon = Icons.Outlined.ViewKanban,
            testTag = "nav_projects"
        ),
        NavTabItem(
            destination = AppDestination.Operations,
            label = strings.tabOperations,
            selectedIcon = Icons.Filled.MonitorHeart,
            unselectedIcon = Icons.Outlined.MonitorHeart,
            testTag = "nav_operations"
        ),
        NavTabItem(
            destination = AppDestination.Company,
            label = strings.tabCompany,
            selectedIcon = Icons.Filled.Apartment,
            unselectedIcon = Icons.Outlined.Apartment,
            testTag = "nav_company"
        ),
        NavTabItem(
            destination = AppDestination.Meetings,
            label = strings.tabMeetings,
            selectedIcon = Icons.Filled.Groups,
            unselectedIcon = Icons.Outlined.Groups,
            testTag = "nav_meetings"
        ),
        NavTabItem(
            destination = AppDestination.Files,
            label = strings.tabFiles,
            selectedIcon = Icons.Filled.FolderOpen,
            unselectedIcon = Icons.Outlined.FolderOpen,
            testTag = "nav_files"
        ),
        NavTabItem(
            destination = AppDestination.Settings,
            label = strings.tabSettings,
            selectedIcon = Icons.Filled.Settings,
            unselectedIcon = Icons.Outlined.Settings,
            testTag = "nav_settings"
        )
    )

    val navigateToTab: (AppDestination) -> Unit = { dest ->
        navController.navigate(dest) {
            popUpTo(navController.graph.findStartDestination().id) {
                saveState = true
            }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useNavigationRail = maxWidth >= 840.dp

        Scaffold(
            contentWindowInsets = WindowInsets.safeDrawing,
            containerColor = MaterialTheme.colorScheme.background,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            topBar = {
                if (!isSubScreen) {
                    TopAppBar(
                        colors = TopAppBarDefaults.topAppBarColors(
                            containerColor = MaterialTheme.colorScheme.surface
                        ),
                        title = {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Column {
                                    Text(
                                        text = strings.appTitle,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                                        Surface(
                                            color = MaterialTheme.colorScheme.primaryContainer,
                                            shape = MaterialTheme.shapes.small
                                        ) {
                                            Text(
                                                text = strings.chairmanRole,
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                            )
                                        }
                                        if (dashboardState.limitsConfig.companyPaused) {
                                            Surface(
                                                color = MaterialTheme.colorScheme.errorContainer,
                                                shape = MaterialTheme.shapes.small
                                            ) {
                                                Text(
                                                    text = "PAUSED",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.onErrorContainer,
                                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        },
                        actions = {
                            val activeRouteLabel = routingState.liveSnapshot.defaultRoute?.modelId
                                ?.substringAfterLast('/')
                                ?: dashboardState.defaultModel.modelId?.substringAfterLast('/')
                                ?: strings.routingNoDefaultModel
                            val hasOpenCircuit = routingState.liveSnapshot.hasOpenCircuit
                            Surface(
                                onClick = { showQuickRouteSheet = true },
                                color = if (hasOpenCircuit) {
                                    semanticColors.warning.copy(alpha = 0.16f)
                                } else {
                                    MaterialTheme.colorScheme.secondaryContainer
                                },
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier
                                    .padding(end = 4.dp)
                                    .testTag("topbar_route_chip")
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Icon(
                                        imageVector = if (hasOpenCircuit) Icons.Outlined.WarningAmber else Icons.Outlined.Route,
                                        contentDescription = strings.routingChipDesc,
                                        tint = if (hasOpenCircuit) semanticColors.warning else MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.size(16.dp)
                                    )
                                    Text(
                                        text = activeRouteLabel,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.widthIn(max = 128.dp)
                                    )
                                }
                            }
                            IconButton(
                                onClick = {
                                    val nextLang = if (uiState.language == AppLanguage.AR) {
                                        AppLanguage.EN
                                    } else {
                                        AppLanguage.AR
                                    }
                                    onLanguageChange(nextLang)
                                },
                                modifier = Modifier.testTag("topbar_language_toggle")
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Translate,
                                    contentDescription = strings.settingsLanguageTitle
                                )
                            }
                            IconButton(
                                onClick = {
                                    val nextTheme = if (uiState.themeMode == AppThemeMode.DARK) {
                                        AppThemeMode.LIGHT
                                    } else {
                                        AppThemeMode.DARK
                                    }
                                    onThemeModeChange(nextTheme)
                                },
                                modifier = Modifier.testTag("topbar_theme_toggle")
                            ) {
                                Icon(
                                    imageVector = if (uiState.themeMode == AppThemeMode.DARK) {
                                        Icons.Outlined.LightMode
                                    } else {
                                        Icons.Outlined.DarkMode
                                    },
                                    contentDescription = strings.settingsThemeTitle
                                )
                            }
                        }
                    )
                }
            },
            bottomBar = {
                if (!useNavigationRail && !isSubScreen) {
                    NavigationBar(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.testTag("bottom_navigation_bar")
                    ) {
                        tabs.forEach { tab ->
                            val selected = currentDestination?.hasRoute(tab.destination::class) == true
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.destination) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label,
                                        modifier = Modifier.size(22.dp)
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        maxLines = 1,
                                        softWrap = false,
                                        overflow = TextOverflow.Ellipsis,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useNavigationRail && !isSubScreen) {
                    NavigationRail(
                        containerColor = MaterialTheme.colorScheme.surface,
                        modifier = Modifier
                            .fillMaxHeight()
                            .testTag("navigation_rail")
                    ) {
                        tabs.forEach { tab ->
                            val selected = currentDestination?.hasRoute(tab.destination::class) == true
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateToTab(tab.destination) },
                                icon = {
                                    Icon(
                                        imageVector = if (selected) tab.selectedIcon else tab.unselectedIcon,
                                        contentDescription = tab.label
                                    )
                                },
                                label = {
                                    Text(
                                        text = tab.label,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                },
                                modifier = Modifier.testTag(tab.testTag)
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                    NavHost(
                        navController = navController,
                        startDestination = AppDestination.Command
                    ) {
                        composable<AppDestination.Command> {
                            CommandScreen(
                                strings = strings,
                                language = uiState.language,
                                state = commandState,
                                events = commandEvents,
                                onRetry = onRetryCommand,
                                onSubmitRequest = onSubmitCommandRequest,
                                onAnswerClarification = onAnswerClarification,
                                onSubmitClarifications = onSubmitClarifications,
                                onRunRouting = onRunCommandRouting,
                                onSelectProject = onSelectCommandProject,
                                onOpenApprovals = { projId ->
                                    onSelectPlanProject(projId)
                                    navigateToTab(AppDestination.Projects)
                                },
                                onRunDemoProject = { lang ->
                                    onRunDemoProject(lang) { projId ->
                                        onSelectPlanProject(projId)
                                        navigateToTab(AppDestination.Projects)
                                    }
                                }
                            )
                        }
                        composable<AppDestination.Projects> {
                            ProjectsTabScreen(
                                strings = strings,
                                language = uiState.language,
                                state = planReviewState,
                                events = planReviewEvents,
                                onRetry = onRetryPlanReview,
                                onSelectProject = onSelectPlanProject,
                                onGeneratePlan = onGeneratePlan,
                                onLockPlan = onLockPlan,
                                onRejectPlan = onRejectPlan,
                                onToggleAutoApprove = onToggleAutoApprove,
                                onUpdateTask = onUpdateTask,
                                onReorderTask = onReorderTask,
                                onSubmitChangeRequest = onSubmitChangeRequest,
                                onDecideChangeRequest = onDecideChangeRequest,
                                onStartExecution = onStartExecution,
                                onPauseExecution = onPauseExecution,
                                onResumeExecution = onResumeExecution,
                                onStopExecution = onStopExecution,
                                onUnblockTask = onUnblockTask,
                                onOpenTaskResult = { projectId, taskId ->
                                    navController.navigate(AppDestination.TaskResult(projectId, taskId))
                                },
                                onOpenDelivery = { projectId ->
                                    navController.navigate(AppDestination.Delivery(projectId))
                                },
                                onRunFinalQa = onRunFinalQa,
                                onApproveBudget = onApproveBudget
                            )
                        }
                        composable<AppDestination.Delivery> { entry ->
                            val route = entry.toRoute<AppDestination.Delivery>()
                            val contentData = (planReviewState as? ScreenUiState.Content)?.data
                            val proj = contentData?.projects?.firstOrNull { it.id == route.projectId } ?: contentData?.project
                            val employeesById = (companyState as? ScreenUiState.Content)?.data?.employees
                                ?.associateBy { it.id }
                                .orEmpty()
                            DeliveryScreen(
                                strings = strings,
                                project = proj,
                                reviews = contentData?.projectReviews.orEmpty(),
                                files = contentData?.projectFiles.orEmpty(),
                                employeesById = employeesById,
                                execSummaryText = execSummaryText,
                                onLoadExecSummary = onLoadExecSummary,
                                onRunFinalQa = onRunFinalQa,
                                onDecideSignOff = onDecideSignOff,
                                onArchiveProject = onArchiveProject,
                                onShareFile = { ctx, record -> filesViewModel?.shareFile(ctx, record) },
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable<AppDestination.TaskResult> { entry ->
                            val route = entry.toRoute<AppDestination.TaskResult>()
                            val contentData = (planReviewState as? ScreenUiState.Content)?.data
                            val task = contentData?.tasks?.firstOrNull { it.id == route.taskId }
                            val employeesById = (companyState as? ScreenUiState.Content)?.data?.employees
                                ?.associateBy { it.id }
                                .orEmpty()
                            val reviews by onObserveTaskReviews(route.taskId)
                                .collectAsStateWithLifecycle(initialValue = emptyList())
                            TaskResultScreen(
                                strings = strings,
                                task = task,
                                employeesById = employeesById,
                                reviews = reviews,
                                onUnblockTask = onUnblockTask,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable<AppDestination.Company> {
                            CompanyScreen(
                                strings = strings,
                                language = uiState.language,
                                state = companyState,
                                events = companyEvents,
                                onRetry = onRetryCompany,
                                onOpenDepartment = { deptId ->
                                    navController.navigate(AppDestination.DepartmentDetail(deptId))
                                },
                                onOpenEmployee = { empId ->
                                    navController.navigate(AppDestination.EmployeeProfile(empId))
                                },
                                onOpenDm = { empId ->
                                    onOpenEmployeeDm(empId)
                                    navController.navigate(AppDestination.EmployeeDm(empId))
                                },
                                onSaveEmployee = onSaveEmployee,
                                onMergeDepartments = onMergeDepartments,
                                onSaveHandbook = onSaveHandbook,
                                onResetHandbook = onResetHandbook
                            )
                        }
                        composable<AppDestination.DepartmentDetail> { entry ->
                            val route = entry.toRoute<AppDestination.DepartmentDetail>()
                            DepartmentDetailScreen(
                                departmentId = route.departmentId,
                                strings = strings,
                                language = uiState.language,
                                companyState = companyState,
                                onBack = { navController.popBackStack() },
                                onOpenEmployee = { empId ->
                                    navController.navigate(AppDestination.EmployeeProfile(empId))
                                },
                                onOpenDm = { empId ->
                                    onOpenEmployeeDm(empId)
                                    navController.navigate(AppDestination.EmployeeDm(empId))
                                },
                                onSaveDepartment = onSaveDepartment,
                                onSaveEmployee = onSaveEmployee
                            )
                        }
                        composable<AppDestination.EmployeeProfile> { entry ->
                            val route = entry.toRoute<AppDestination.EmployeeProfile>()
                            val memories by onObserveEmployeeMemories(route.employeeId)
                                .collectAsStateWithLifecycle(initialValue = emptyList())
                            EmployeeProfileScreen(
                                employeeId = route.employeeId,
                                strings = strings,
                                language = uiState.language,
                                companyState = companyState,
                                memories = memories,
                                onBack = { navController.popBackStack() },
                                onOpenDm = { empId ->
                                    onOpenEmployeeDm(empId)
                                    navController.navigate(AppDestination.EmployeeDm(empId))
                                },
                                onSetStatus = onSetEmployeeStatus,
                                onMoveEmployee = onMoveEmployee,
                                onSaveEmployee = onSaveEmployee
                            )
                        }
                        composable<AppDestination.EmployeeDm> { entry ->
                            val route = entry.toRoute<AppDestination.EmployeeDm>()
                            LaunchedEffect(route.employeeId) {
                                onOpenEmployeeDm(route.employeeId)
                            }
                            EmployeeDmScreen(
                                strings = strings,
                                language = uiState.language,
                                uiState = dmState,
                                onSendMessage = { text -> onSendDmMessage(text, uiState.language) },
                                onStopStreaming = onStopDmStreaming,
                                onClearHistory = onClearDmHistory,
                                onBack = { navController.popBackStack() },
                                onResumeCheckpoint = { approve -> onResumeDmCheckpoint(uiState.language, approve) },
                                onDismissApproval = onDismissDmApproval
                            )
                        }
                        composable<AppDestination.Meetings> {
                            MeetingsScreen(
                                strings = strings,
                                language = uiState.language,
                                uiState = meetingsState,
                                events = meetingsEvents,
                                onSelectMeeting = onSelectMeeting,
                                onSelectDepartment = onSelectChannelDepartment,
                                onStartMeeting = onStartMeeting,
                                onInterjectInMeeting = onInterjectInMeeting,
                                onConvertActionItems = onConvertMeetingActionItems,
                                onSendChannelMessage = onSendChannelMessage,
                                onOpenDm = { empId ->
                                    onOpenEmployeeDm(empId)
                                    navController.navigate(AppDestination.EmployeeDm(empId))
                                }
                            )
                        }
                        composable<AppDestination.Files> {
                            if (filesViewModel != null) {
                                FilesScreen(strings = strings, viewModel = filesViewModel)
                            } else {
                                com.example.ui.components.StateScaffold(
                                    state = ScreenUiState.Empty(
                                        title = strings.filesEmptyTitle,
                                        subtitle = strings.filesEmptySubtitle
                                    ),
                                    emptyIcon = Icons.Outlined.FolderOpen,
                                    loadingLabel = strings.loadingLabel,
                                    errorTitle = strings.errorDefaultTitle,
                                    retryLabel = strings.retryLabel,
                                    onRetry = {},
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(16.dp)
                                        .testTag("screen_files")
                                ) {}
                            }
                        }
                        composable<AppDestination.Operations> {
                            com.example.ui.screens.OperationsScreen(
                                strings = strings,
                                uiState = operationsState,
                                events = operationsEvents,
                                onSelectCategory = onSelectOperationCategory,
                                onSearchQueryChange = onOperationSearchChange,
                                onDecideApproval = onDecideApproval,
                                onClearLog = onClearOperationsLog,
                                onOpenSkills = { navController.navigate(AppDestination.Skills) },
                                onOpenAutomations = { navController.navigate(AppDestination.Automations) },
                                onAddMemoryEntry = onAddCuratedMemory,
                                onOpenTerminal = { navController.navigate(AppDestination.Terminal) }
                            )
                        }
                        composable<AppDestination.Terminal> {
                            com.example.ui.screens.TerminalScreen(
                                strings = strings,
                                uiState = terminalState,
                                events = terminalEvents,
                                onSelectMode = onSelectTerminalMode,
                                onCommandChange = onTerminalCommandChange,
                                onWorkdirChange = onTerminalWorkdirChange,
                                onInsertQuickCommand = onTerminalInsertQuickCommand,
                                onEnableTermux = onTerminalEnableTermux,
                                onRunCommand = onTerminalRunCommand,
                                onClearHistory = onTerminalClearHistory,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable<AppDestination.Skills> {
                            com.example.ui.screens.SkillsScreen(
                                strings = strings,
                                uiState = skillsState,
                                events = skillsEvents,
                                onSelectCategory = onSelectSkillCategory,
                                onSearchQueryChange = onSkillSearchChange,
                                onSaveSkill = onSaveSkill,
                                onToggleSkill = onToggleSkill,
                                onDeleteSkill = onDeleteSkill,
                                onImportSkillUri = onImportSkillUri,
                                onExportSkillsZipUri = onExportSkillsZipUri,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable<AppDestination.Automations> {
                            com.example.ui.screens.AutomationsScreen(
                                strings = strings,
                                uiState = automationsState,
                                events = automationsEvents,
                                onCreateAutomation = onCreateAutomation,
                                onToggleAutomation = onToggleAutomation,
                                onRunNow = onRunAutomationNow,
                                onDeleteAutomation = onDeleteAutomation,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable<AppDestination.Settings> {
                            SettingsScreen(
                                strings = strings,
                                state = uiState.settingsState,
                                dashboardState = dashboardState,
                                events = settingsEvents,
                                onLanguageChange = onLanguageChange,
                                onThemeModeChange = onThemeModeChange,
                                onSaveProvider = onSaveProvider,
                                onDeleteProvider = onDeleteProvider,
                                onToggleProviderEnabled = onToggleProviderEnabled,
                                onTestConnection = onTestConnection,
                                onFetchModels = onFetchModels,
                                onSaveModel = onSaveModel,
                                onDeleteModel = onDeleteModel,
                                onSetDefaultModel = onSetDefaultModel,
                                onSetUtilityModel = onSetUtilityModel,
                                onProbeModel = onProbeModel,
                                onOpenPlayground = { navController.navigate(AppDestination.Playground) },
                                onRetry = onRetrySettings,
                                onSaveSearchSettings = onSaveSearchSettings,
                                onToggleAllowPrivateUrls = onToggleAllowPrivateUrls,
                                onUploadKnowledgeUri = onUploadKnowledgeUri,
                                onDeleteKnowledgeDoc = onDeleteKnowledgeDoc,
                                onSearchKnowledge = onSearchKnowledge,
                                onSaveLimits = onSaveLimits,
                                onToggleCompanyPaused = onToggleCompanyPaused,
                                onToggleBiometric = onToggleBiometric,
                                onOpenAuditDashboard = { navController.navigate(AppDestination.AuditLog) },
                                onExportZip = onExportZip,
                                onImportZip = onImportZip,
                                onShowSettingsMessage = onShowSettingsMessage,
                                onOpenRouting = { navController.navigate(AppDestination.Routing) },
                                termuxSetupCommands = termuxSetupCommands,
                                onToggleHermesSetting = onToggleHermesSetting,
                                onOpenOperations = { navigateToTab(AppDestination.Operations) },
                                onOpenSkills = { navController.navigate(AppDestination.Skills) },
                                onOpenAutomations = { navController.navigate(AppDestination.Automations) },
                                onMountPhoneFolder = onMountPhoneFolder,
                                onUnmountPhoneFolder = onUnmountPhoneFolder,
                                onSaveMcpServer = onSaveMcpServer,
                                onSyncMcpServer = onSyncMcpServer,
                                onToggleMcpServer = onToggleMcpServer,
                                onDeleteMcpServer = onDeleteMcpServer,
                                onSaveTermuxSettings = onSaveTermuxSettings,
                                onTestTermuxBridge = onTestTermuxBridge,
                                onSaveTelegramSettings = onSaveTelegramSettings,
                                onTestTelegram = onTestTelegram,
                                onPollTelegram = onPollTelegram,
                                onOpenTerminal = { navController.navigate(AppDestination.Terminal) },
                                onAddProviderKey = onAddProviderKey,
                                onToggleProviderKey = onToggleProviderKey,
                                onDeleteProviderKey = onDeleteProviderKey
                            )
                        }
                        composable<AppDestination.AuditLog> {
                            com.example.ui.screens.AuditLogScreen(
                                strings = strings,
                                uiState = auditState,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable<AppDestination.Routing> {
                            val defaultRoute = routingState.liveSnapshot.defaultRoute
                            RoutingScreen(
                                strings = strings,
                                language = uiState.language,
                                uiState = routingState,
                                onSelectProfile = onSelectRoutingProfile,
                                onResetCircuit = onResetCircuitBreaker,
                                onResetAllCircuits = onResetAllCircuits,
                                onSaveRateLimit = onSaveProviderRateLimit,
                                onClearOverride = onClearScopeOverride,
                                onApplyDefaultToAll = { provId, modelId ->
                                    onBulkApplyAllRoutes(provId, modelId)
                                },
                                onResetAllOverrides = onResetAllRouteOverrides,
                                onUndo = onUndoRouteSwitch,
                                onBack = { navController.popBackStack() }
                            )
                        }
                        composable<AppDestination.Playground> {
                            PlaygroundScreen(
                                strings = strings,
                                uiState = playgroundState,
                                onSelectProvider = onSelectPlaygroundProvider,
                                onSelectModel = onSelectPlaygroundModel,
                                onAttachImage = onAttachPlaygroundImage,
                                onClearAttachment = onClearPlaygroundAttachment,
                                onSendMessage = onSendPlaygroundMessage,
                                onStopStreaming = onStopPlaygroundStreaming,
                                onClearHistory = onClearPlaygroundHistory,
                                onBack = { navController.popBackStack() }
                            )
                        }
                    }
                }
            }
        }

        if (showQuickRouteSheet) {
            val activeProjectId = (commandState as? ScreenUiState.Content)?.data?.activeProject?.id
                ?: (planReviewState as? ScreenUiState.Content)?.data?.project?.id
            QuickRouteSwitcherSheet(
                strings = strings,
                language = uiState.language,
                uiState = routingState,
                activeProjectId = activeProjectId,
                onDismiss = { showQuickRouteSheet = false },
                onSelectProfile = onSelectRoutingProfile,
                onSwitchRoute = onQuickSwitchRoute,
                onBulkApplyAll = onBulkApplyAllRoutes,
                onBulkApplyDept = onBulkApplyDeptRoutes,
                onResetOverrides = onResetAllRouteOverrides,
                onUndo = onUndoRouteSwitch,
                onOpenRoutingScreen = { navController.navigate(AppDestination.Routing) }
            )
        }
    }
}
