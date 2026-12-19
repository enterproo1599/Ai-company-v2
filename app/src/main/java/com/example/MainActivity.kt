package com.example

import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.biometric.BiometricManager
import androidx.biometric.BiometricPrompt
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.example.domain.models.RouteScopeKind
import com.example.ui.AiCompanyShell
import com.example.ui.CockpitExtras
import com.example.ui.MainViewModel
import com.example.ui.screens.AuditLogViewModel
import com.example.ui.screens.AutomationsViewModel
import com.example.ui.screens.CommandViewModel
import com.example.ui.screens.CompanyViewModel
import com.example.ui.screens.EmployeeDmViewModel
import com.example.ui.screens.FilesViewModel
import com.example.ui.screens.HermesServersViewModel
import com.example.ui.screens.LearningInboxViewModel
import com.example.ui.screens.MeetingsViewModel
import com.example.ui.screens.OperationsViewModel
import com.example.ui.screens.PlanReviewViewModel
import com.example.ui.screens.PlaygroundViewModel
import com.example.ui.screens.RoutingViewModel
import com.example.ui.screens.RuntimeSetupViewModel
import com.example.ui.screens.SettingsViewModel
import com.example.ui.screens.SkillsViewModel
import com.example.ui.screens.TerminalViewModel
import com.example.ui.theme.AiCompanyTheme
import com.example.ui.theme.rememberAppStrings
import org.koin.androidx.compose.koinViewModel

class MainActivity : FragmentActivity() {

    private fun launchBiometricAuth(
        title: String,
        onSuccess: () -> Unit,
        onError: (String) -> Unit
    ) {
        val authenticators = BiometricManager.Authenticators.BIOMETRIC_STRONG or
            BiometricManager.Authenticators.DEVICE_CREDENTIAL
        val canAuth = BiometricManager.from(this).canAuthenticate(authenticators)
        if (canAuth != BiometricManager.BIOMETRIC_SUCCESS) {
            onSuccess()
            return
        }
        val executor = ContextCompat.getMainExecutor(this)
        val prompt = BiometricPrompt(
            this,
            executor,
            object : BiometricPrompt.AuthenticationCallback() {
                override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                    onSuccess()
                }

                override fun onAuthenticationError(errorCode: Int, errString: CharSequence) {
                    onError(errString.toString())
                }
            }
        )
        val info = BiometricPrompt.PromptInfo.Builder()
            .setTitle(title)
            .setAllowedAuthenticators(authenticators)
            .build()
        prompt.authenticate(info)
    }

    private val pendingSharedPrompt = kotlinx.coroutines.flow.MutableStateFlow<String?>(null)

    private fun captureShareIntent(incoming: android.content.Intent?) {
        val wsRoot = java.io.File(filesDir, "ai_company_workspace")
        val payload = com.example.ui.ShareIntentParser.parse(incoming, contentResolver, wsRoot) ?: return
        val prompt = payload.toSoloPrompt()
        if (prompt.isNotBlank()) {
            pendingSharedPrompt.value = prompt
        }
    }

    override fun onNewIntent(intent: android.content.Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        captureShareIntent(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        captureShareIntent(intent)
        enableEdgeToEdge()
        setContent {
            val mainViewModel: MainViewModel = koinViewModel()
            val settingsViewModel: SettingsViewModel = koinViewModel()
            val playgroundViewModel: PlaygroundViewModel = koinViewModel()
            val companyViewModel: CompanyViewModel = koinViewModel()
            val dmViewModel: EmployeeDmViewModel = koinViewModel()
            val commandViewModel: CommandViewModel = koinViewModel()
            val planReviewViewModel: PlanReviewViewModel = koinViewModel()
            val meetingsViewModel: MeetingsViewModel = koinViewModel()
            val filesViewModel: FilesViewModel = koinViewModel()
            val auditLogViewModel: AuditLogViewModel = koinViewModel()
            val routingViewModel: RoutingViewModel = koinViewModel()
            val operationsViewModel: OperationsViewModel = koinViewModel()
            val skillsViewModel: SkillsViewModel = koinViewModel()
            val automationsViewModel: AutomationsViewModel = koinViewModel()
            val terminalViewModel: TerminalViewModel = koinViewModel()
            val learningInboxViewModel: LearningInboxViewModel = koinViewModel()
            val runtimeSetupViewModel: RuntimeSetupViewModel = koinViewModel()
            val hermesServersViewModel: HermesServersViewModel = koinViewModel()

            val uiState by mainViewModel.uiState.collectAsStateWithLifecycle()
            val dashboardState by settingsViewModel.dashboardState.collectAsStateWithLifecycle()
            val playgroundState by playgroundViewModel.uiState.collectAsStateWithLifecycle()
            val companyState by companyViewModel.uiState.collectAsStateWithLifecycle()
            val dmState by dmViewModel.uiState.collectAsStateWithLifecycle()
            val commandState by commandViewModel.uiState.collectAsStateWithLifecycle()
            val planReviewState by planReviewViewModel.uiState.collectAsStateWithLifecycle()
            val execSummaryText by planReviewViewModel.execSummaryText.collectAsStateWithLifecycle()
            val meetingsState by meetingsViewModel.uiState.collectAsStateWithLifecycle()
            val auditState by auditLogViewModel.uiState.collectAsStateWithLifecycle()
            val routingState by routingViewModel.uiState.collectAsStateWithLifecycle()
            val operationsState by operationsViewModel.uiState.collectAsStateWithLifecycle()
            val skillsState by skillsViewModel.uiState.collectAsStateWithLifecycle()
            val automationsState by automationsViewModel.uiState.collectAsStateWithLifecycle()
            val terminalState by terminalViewModel.uiState.collectAsStateWithLifecycle()
            val learningInboxState by learningInboxViewModel.uiState.collectAsStateWithLifecycle()
            val runtimeSetupState by runtimeSetupViewModel.uiState.collectAsStateWithLifecycle()
            val hermesServersState by hermesServersViewModel.uiState.collectAsStateWithLifecycle()
            val cockpitExtras = buildCockpitExtras(
                companyViewModel = companyViewModel,
                dmViewModel = dmViewModel,
                learningInboxState = learningInboxState,
                learningInboxViewModel = learningInboxViewModel,
                runtimeSetupState = runtimeSetupState,
                runtimeSetupViewModel = runtimeSetupViewModel,
                hermesServersState = hermesServersState,
                hermesServersViewModel = hermesServersViewModel
            )

            var isSessionUnlocked by remember { mutableStateOf(false) }
            var authError by remember { mutableStateOf<String?>(null) }
            val strings = rememberAppStrings(uiState.language)
            val biometricEnabled = dashboardState.limitsConfig.biometricLockEnabled

            val pendingShare by pendingSharedPrompt.collectAsStateWithLifecycle()
            LaunchedEffect(pendingShare) {
                val prompt = pendingShare ?: return@LaunchedEffect
                pendingSharedPrompt.value = null
                dmViewModel.openEmployee("emp_ceo")
                dmViewModel.selectMode("SOLO")
                dmViewModel.sendMessage(prompt, uiState.language)
            }

            LaunchedEffect(biometricEnabled) {
                if (biometricEnabled && !isSessionUnlocked) {
                    launchBiometricAuth(
                        title = strings.biometricUnlockTitle,
                        onSuccess = {
                            authError = null
                            isSessionUnlocked = true
                        },
                        onError = { msg -> authError = msg }
                    )
                }
            }

            AiCompanyTheme(
                themeMode = uiState.themeMode,
                language = uiState.language
            ) {
                if (biometricEnabled && !isSessionUnlocked) {
                    Surface(modifier = Modifier.fillMaxSize()) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(32.dp),
                            verticalArrangement = Arrangement.Center,
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Icon(
                                imageVector = Icons.Outlined.Lock,
                                contentDescription = strings.biometricUnlockTitle,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(64.dp)
                            )
                            Spacer(Modifier.height(16.dp))
                            Text(
                                text = strings.biometricUnlockTitle,
                                style = MaterialTheme.typography.headlineSmall,
                                textAlign = TextAlign.Center
                            )
                            authError?.let { err ->
                                Spacer(Modifier.height(8.dp))
                                Text(
                                    text = err,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.error,
                                    textAlign = TextAlign.Center
                                )
                            }
                            Spacer(Modifier.height(24.dp))
                            Button(
                                onClick = {
                                    launchBiometricAuth(
                                        title = strings.biometricUnlockTitle,
                                        onSuccess = {
                                            authError = null
                                            isSessionUnlocked = true
                                        },
                                        onError = { msg -> authError = msg }
                                    )
                                },
                                modifier = Modifier.testTag("biometric_unlock_button")
                            ) {
                                Text(strings.biometricUnlockBtn)
                            }
                        }
                    }
                } else {
                    AiCompanyShell(
                        uiState = uiState,
                        dashboardState = dashboardState,
                        settingsEvents = settingsViewModel.events,
                        playgroundState = playgroundState,
                        onLanguageChange = mainViewModel::setLanguage,
                        onThemeModeChange = mainViewModel::setThemeMode,
                        onRetrySettings = mainViewModel::refreshDatabaseHealth,
                        onSaveProvider = settingsViewModel::saveProvider,
                        onDeleteProvider = settingsViewModel::deleteProvider,
                        onToggleProviderEnabled = settingsViewModel::toggleEnabled,
                        onAddProviderKey = settingsViewModel::addProviderKey,
                        onToggleProviderKey = settingsViewModel::toggleProviderKey,
                        onDeleteProviderKey = settingsViewModel::deleteProviderKey,
                        onTestConnection = settingsViewModel::testConnection,
                        onFetchModels = settingsViewModel::fetchModels,
                        onSaveModel = settingsViewModel::saveModel,
                        onDeleteModel = settingsViewModel::deleteModel,
                        onSetDefaultModel = settingsViewModel::setDefaultModel,
                        onSetUtilityModel = settingsViewModel::setUtilityModel,
                        onProbeModel = settingsViewModel::probeModelCapabilities,
                        onSelectPlaygroundProvider = playgroundViewModel::selectProvider,
                        onSelectPlaygroundModel = playgroundViewModel::selectModel,
                        onAttachPlaygroundImage = playgroundViewModel::attachImage,
                        onClearPlaygroundAttachment = playgroundViewModel::clearAttachment,
                        onSendPlaygroundMessage = playgroundViewModel::sendMessage,
                        onStopPlaygroundStreaming = playgroundViewModel::stopStreaming,
                        onClearPlaygroundHistory = playgroundViewModel::clearHistory,
                        companyState = companyState,
                        companyEvents = companyViewModel.events,
                        onRetryCompany = companyViewModel::ensureSeeded,
                        onObserveEmployeeMemories = companyViewModel::observeEmployeeMemories,
                        onSaveEmployee = companyViewModel::saveEmployee,
                        onSetEmployeeStatus = companyViewModel::setEmployeeStatus,
                        onMoveEmployee = companyViewModel::moveEmployee,
                        onSaveDepartment = companyViewModel::saveDepartment,
                        onMergeDepartments = companyViewModel::mergeDepartments,
                        onSaveHandbook = companyViewModel::saveHandbook,
                        onResetHandbook = companyViewModel::resetHandbook,
                        dmState = dmState,
                        onOpenEmployeeDm = dmViewModel::openEmployee,
                        onSendDmMessage = dmViewModel::sendMessage,
                        onStopDmStreaming = dmViewModel::stopStreaming,
                        onClearDmHistory = dmViewModel::clearHistory,
                        onResumeDmCheckpoint = dmViewModel::resumeCheckpoint,
                        onDismissDmApproval = dmViewModel::dismissApproval,
                        commandState = commandState,
                        commandEvents = commandViewModel.events,
                        onRetryCommand = commandViewModel::clearError,
                        onSubmitCommandRequest = commandViewModel::submitRequest,
                        onAnswerClarification = commandViewModel::answerClarification,
                        onSubmitClarifications = commandViewModel::submitClarifications,
                        onRunCommandRouting = commandViewModel::runCooRouting,
                        onSelectCommandProject = { projId ->
                            commandViewModel.selectProject(projId)
                            planReviewViewModel.selectProject(projId)
                        },
                        planReviewState = planReviewState,
                        planReviewEvents = planReviewViewModel.events,
                        onRetryPlanReview = planReviewViewModel::clearError,
                        onSelectPlanProject = { projId ->
                            planReviewViewModel.selectProject(projId)
                            commandViewModel.selectProject(projId)
                        },
                        onGeneratePlan = planReviewViewModel::generatePlan,
                        onLockPlan = { projId -> planReviewViewModel.approveAndLockPlan(projId) },
                        onRejectPlan = planReviewViewModel::rejectPlan,
                        onToggleAutoApprove = planReviewViewModel::setAutoApprove,
                        onUpdateTask = planReviewViewModel::updateTask,
                        onReorderTask = planReviewViewModel::reorderTask,
                        onSubmitChangeRequest = planReviewViewModel::submitChangeRequest,
                        onDecideChangeRequest = { crId, approve -> planReviewViewModel.decideChangeRequest(crId, approve) },
                        onStartExecution = planReviewViewModel::startExecution,
                        onPauseExecution = planReviewViewModel::pauseExecution,
                        onResumeExecution = planReviewViewModel::resumeExecution,
                        onStopExecution = planReviewViewModel::stopExecution,
                        onUnblockTask = planReviewViewModel::unblockTask,
                        onObserveTaskReviews = planReviewViewModel::observeReviews,
                        onSaveSearchSettings = settingsViewModel::saveSearchSettings,
                        onToggleAllowPrivateUrls = settingsViewModel::setAllowPrivateUrls,
                        onUploadKnowledgeUri = settingsViewModel::uploadKnowledgeDocument,
                        onDeleteKnowledgeDoc = settingsViewModel::deleteKnowledgeDoc,
                        onSearchKnowledge = settingsViewModel::searchKnowledge,
                        filesViewModel = filesViewModel,
                        execSummaryText = execSummaryText,
                        onLoadExecSummary = planReviewViewModel::loadExecSummary,
                        onRunFinalQa = planReviewViewModel::runFinalQa,
                        onDecideSignOff = planReviewViewModel::decideSignOff,
                        onArchiveProject = planReviewViewModel::archiveProject,
                        onApproveBudget = planReviewViewModel::approveBudgetOverrun,
                        meetingsState = meetingsState,
                        meetingsEvents = meetingsViewModel.events,
                        onSelectMeeting = meetingsViewModel::selectMeeting,
                        onSelectChannelDepartment = meetingsViewModel::selectDepartment,
                        onStartMeeting = meetingsViewModel::startMeeting,
                        onInterjectInMeeting = meetingsViewModel::interjectInMeeting,
                        onConvertMeetingActionItems = meetingsViewModel::convertActionItems,
                        onSendChannelMessage = meetingsViewModel::sendChannelMessage,
                        auditState = auditState,
                        onSaveLimits = settingsViewModel::saveLimits,
                        onToggleCompanyPaused = settingsViewModel::setCompanyPaused,
                        onToggleBiometric = { wantEnable ->
                            if (wantEnable) isSessionUnlocked = true
                            settingsViewModel.setBiometricLock(wantEnable)
                        },
                        onExportZip = settingsViewModel::exportCompanyZip,
                        onImportZip = settingsViewModel::importCompanyZip,
                        onShowSettingsMessage = settingsViewModel::emitMessage,
                        onRunDemoProject = commandViewModel::runDemoProject,
                        routingState = routingState,
                        routingEvents = routingViewModel.events,
                        onSelectRoutingProfile = routingViewModel::setRoutingProfile,
                        onQuickSwitchRoute = { scope, scopeId, providerId, modelId ->
                            when (scope) {
                                RouteScopeKind.COMPANY_DEFAULT -> routingViewModel.switchDefault(providerId, modelId)
                                RouteScopeKind.UTILITY -> routingViewModel.switchUtility(providerId, modelId)
                                RouteScopeKind.DEPARTMENT -> if (!scopeId.isNullOrBlank()) {
                                    routingViewModel.switchDepartment(scopeId, providerId, modelId)
                                }
                                RouteScopeKind.EMPLOYEE -> if (!scopeId.isNullOrBlank()) {
                                    routingViewModel.switchEmployee(scopeId, providerId, modelId)
                                }
                                RouteScopeKind.PROJECT -> if (!scopeId.isNullOrBlank()) {
                                    routingViewModel.switchProject(scopeId, providerId, modelId)
                                }
                                RouteScopeKind.TASK -> Unit
                            }
                        },
                        onBulkApplyAllRoutes = routingViewModel::applyToAllActiveEmployees,
                        onBulkApplyDeptRoutes = routingViewModel::applyToDepartmentEmployees,
                        onResetAllRouteOverrides = routingViewModel::resetAllOverrides,
                        onUndoRouteSwitch = routingViewModel::undoLastSwitch,
                        onResetCircuitBreaker = routingViewModel::resetCircuitBreaker,
                        onResetAllCircuits = routingViewModel::resetAllCircuits,
                        onSaveProviderRateLimit = routingViewModel::saveRateLimit,
                        onClearScopeOverride = routingViewModel::clearScopeOverride,
                        operationsState = operationsState,
                        operationsEvents = operationsViewModel.events,
                        onSelectOperationCategory = operationsViewModel::selectCategory,
                        onOperationSearchChange = operationsViewModel::setSearchQuery,
                        onDecideApproval = operationsViewModel::decideApproval,
                        onClearOperationsLog = operationsViewModel::clearOperationsLog,
                        onAddCuratedMemory = operationsViewModel::addCuratedMemory,
                        skillsState = skillsState,
                        skillsEvents = skillsViewModel.events,
                        onSelectSkillCategory = skillsViewModel::selectCategory,
                        onSkillSearchChange = skillsViewModel::setSearchQuery,
                        onSaveSkill = skillsViewModel::saveSkill,
                        onToggleSkill = skillsViewModel::toggleSkill,
                        onDeleteSkill = skillsViewModel::deleteSkill,
                        onImportSkillUri = skillsViewModel::importFromUri,
                        onExportSkillsZipUri = skillsViewModel::exportAllToUri,
                        automationsState = automationsState,
                        automationsEvents = automationsViewModel.events,
                        onCreateAutomation = automationsViewModel::createAutomation,
                        onToggleAutomation = automationsViewModel::toggleAutomation,
                        onRunAutomationNow = automationsViewModel::runNow,
                        onDeleteAutomation = automationsViewModel::deleteAutomation,
                        onParseNlSchedule = automationsViewModel::parseNaturalLanguageSchedule,
                        onConfirmNlSchedule = automationsViewModel::confirmNaturalLanguageProposal,
                        onDismissNlSchedule = automationsViewModel::dismissNaturalLanguageProposal,
                        termuxSetupCommands = settingsViewModel.buildTermuxSetupText(),
                        onToggleHermesSetting = settingsViewModel::setHermesBooleanSetting,
                        onMountPhoneFolder = { uri, label, ro -> settingsViewModel.mountPhoneFolder(uri, label, ro) },
                        onUnmountPhoneFolder = settingsViewModel::unmountPhoneFolder,
                        onSaveMcpServer = settingsViewModel::saveMcpServer,
                        onSyncMcpServer = settingsViewModel::syncMcpServer,
                        onToggleMcpServer = settingsViewModel::toggleMcpServer,
                        onDeleteMcpServer = settingsViewModel::deleteMcpServer,
                        onSaveTermuxSettings = settingsViewModel::saveTermuxBridgeSettings,
                        onTestTermuxBridge = settingsViewModel::testTermuxOrBridge,
                        onSaveTelegramSettings = settingsViewModel::saveTelegramSettings,
                        onTestTelegram = settingsViewModel::testTelegramBot,
                        onPollTelegram = settingsViewModel::pollTelegramOnce,
                        terminalState = terminalState,
                        terminalEvents = terminalViewModel.events,
                        onSelectTerminalMode = terminalViewModel::selectMode,
                        onTerminalCommandChange = terminalViewModel::setCommandInput,
                        onTerminalWorkdirChange = terminalViewModel::setWorkdirInput,
                        onTerminalInsertQuickCommand = terminalViewModel::insertQuickCommand,
                        onTerminalEnableTermux = terminalViewModel::enableTermuxExecution,
                        onTerminalRunCommand = { terminalViewModel.runCommand() },
                        onTerminalClearHistory = terminalViewModel::clearHistory,
                        cockpitExtras = cockpitExtras
                    )
                }
            }
        }
    }
}

private fun buildCockpitExtras(
    companyViewModel: CompanyViewModel,
    dmViewModel: EmployeeDmViewModel,
    learningInboxState: com.example.ui.screens.LearningInboxUiState,
    learningInboxViewModel: LearningInboxViewModel,
    runtimeSetupState: com.example.ui.screens.RuntimeSetupUiState,
    runtimeSetupViewModel: RuntimeSetupViewModel,
    hermesServersState: com.example.ui.screens.HermesServersUiState,
    hermesServersViewModel: HermesServersViewModel
): CockpitExtras = CockpitExtras(
    onToggleHermesTrusted = companyViewModel::setHermesTrusted,
    onSelectDmMode = dmViewModel::selectMode,
    onToggleDmEngine = dmViewModel::toggleEngine,
    onSteerDmRun = dmViewModel::steerRun,
    onSafeStopDmRun = dmViewModel::safeStopRun,
    onDmApprovalDecision = dmViewModel::decideApproval,
    onApproveDmPlan = dmViewModel::approvePlan,
    onDismissDmPlan = dmViewModel::dismissPlan,
    onSelectDmClarification = dmViewModel::selectClarification,
    onContinueWithoutRuntime = dmViewModel::continueWithoutRuntime,
    learningInboxState = learningInboxState,
    onLearningInboxFilterChange = learningInboxViewModel::setFilter,
    onToggleLearningMode = learningInboxViewModel::toggleLearningMode,
    onToggleLowCostMode = learningInboxViewModel::toggleLowCostMode,
    onAcceptLearning = learningInboxViewModel::accept,
    onRejectLearning = learningInboxViewModel::reject,
    onRollbackLearning = learningInboxViewModel::rollback,
    onLearningForgetQueryChange = learningInboxViewModel::setForgetQuery,
    onLearningForgetSubmit = learningInboxViewModel::forgetAboutQuery,
    runtimeSetupState = runtimeSetupState,
    onRefreshRuntimeProbe = { runtimeSetupViewModel.refreshAll(forceProbe = true) },
    onGenerateAndCopyRuntimeSetup = runtimeSetupViewModel::generateTokenAndBuildSetupCommand,
    onStartRuntimePolling = runtimeSetupViewModel::startHealthPolling,
    onStopRuntimePolling = runtimeSetupViewModel::stopHealthPolling,
    onRunRuntimeSmokeTest = runtimeSetupViewModel::runSmokeTest,
    onSelectRuntimeMode = runtimeSetupViewModel::selectRuntimeMode,
    onSaveRemoteRunner = runtimeSetupViewModel::saveRemoteRunner,
    onTestRemoteRunner = runtimeSetupViewModel::testRemoteConnection,
    onDismissResumableRun = runtimeSetupViewModel::dismissResumableRun,
    onRewindCheckpoint = runtimeSetupViewModel::rewindWorkspace,
    hermesServersState = hermesServersState,
    onSaveHermesServer = hermesServersViewModel::saveServer,
    onTestHermesServer = hermesServersViewModel::testServer,
    onToggleHermesServer = hermesServersViewModel::toggleEnabled,
    onDeleteHermesServer = hermesServersViewModel::deleteServer,
    onExportHermesSkillsZip = hermesServersViewModel::exportSkillsZip,
    onImportHermesSkillsZip = hermesServersViewModel::importSkillsZip
)
