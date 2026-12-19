package com.example.di

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.preferencesDataStore
import androidx.room.Room
import com.example.data.providers.ProviderCircuitBreaker
import com.example.data.providers.ProviderHttpClientFactory
import com.example.data.providers.ProviderRateLimiter
import com.example.data.repositories.OrganizationRepositoryImpl
import com.example.data.repositories.ProviderRepositoryImpl
import com.example.data.repositories.SettingsRepositoryImpl
import com.example.data.room.AppDatabase
import com.example.data.room.AppDatabaseMigrations
import com.example.data.security.AesGcmCipher
import com.example.data.security.AndroidKeyStoreCipher
import com.example.data.security.DataStoreKeyVault
import com.example.data.security.KeyVault
import com.example.domain.repository.OrganizationRepository
import com.example.domain.repository.ProjectRepository
import com.example.domain.repository.ProviderRepository
import com.example.domain.repository.SettingsRepository
import com.example.data.repositories.ProjectRepositoryImpl
import com.example.domain.usecases.CeoIntakeAgent
import com.example.domain.usecases.CooRoutingAgent
import com.example.domain.usecases.PmoPlanningAgent
import com.example.ui.screens.CommandViewModel
import com.example.ui.screens.PlanReviewViewModel
import com.example.data.tools.FileReaders
import com.example.data.tools.KnowledgeBaseManager
import com.example.data.tools.RoleScopedToolExecutor
import com.example.data.tools.WebReaderTool
import com.example.data.tools.WebSearchTool
import com.example.data.tools.WorkspaceManager
import com.example.domain.engine.AgentToolExecutor
import com.example.domain.engine.AgentTurnLoop
import com.example.domain.engine.DagScheduler
import com.example.domain.engine.EscalationManager
import com.example.domain.engine.TaskReviewHook
import com.example.domain.usecases.EmployeeModelResolver
import com.example.domain.usecases.FallbackLlmExecutor
import com.example.domain.usecases.FinalDeliveryCoordinator
import com.example.domain.usecases.MeetingEngine
import com.example.domain.usecases.RiskBasedReviewEngine
import com.example.ui.MainViewModel
import com.example.ui.screens.CompanyViewModel
import com.example.ui.screens.EmployeeDmViewModel
import com.example.ui.screens.MeetingsViewModel
import com.example.ui.screens.PlaygroundViewModel
import com.example.ui.screens.SettingsViewModel
import org.koin.android.ext.koin.androidContext
import org.koin.core.module.dsl.viewModel
import org.koin.dsl.module
import java.io.File

private val Context.vaultDataStore: DataStore<Preferences> by preferencesDataStore(name = "ai_company_key_vault")

val databaseModule = module {
    single {
        Room.databaseBuilder(
            androidContext(),
            AppDatabase::class.java,
            "ai_company.db"
        ).addMigrations(
            AppDatabaseMigrations.MIGRATION_1_2,
            AppDatabaseMigrations.MIGRATION_2_3,
            AppDatabaseMigrations.MIGRATION_3_4,
            AppDatabaseMigrations.MIGRATION_4_5,
            AppDatabaseMigrations.MIGRATION_5_6
        ).build()
    }
    single { get<AppDatabase>().providerDao() }
    single { get<AppDatabase>().organizationDao() }
    single { get<AppDatabase>().projectDao() }
    single { get<AppDatabase>().collaborationDao() }
    single { get<AppDatabase>().storageDao() }
    single { get<AppDatabase>().learningDao() }
    single { get<AppDatabase>().hermesDao() }
    single { get<AppDatabase>().agentV5Dao() }
    single { get<AppDatabase>().v6Dao() }
}

val securityModule = module {
    single<DataStore<Preferences>> { androidContext().vaultDataStore }
    single<AesGcmCipher> { AndroidKeyStoreCipher() }
    single<KeyVault> { DataStoreKeyVault(get(), get()) }
}

val networkModule = module {
    single { ProviderHttpClientFactory.create() }
    single { ProviderRateLimiter() }
    single { ProviderCircuitBreaker() }
}

val repositoryModule = module {
    single<SettingsRepository> { SettingsRepositoryImpl(get()) }
    single { com.example.data.providers.CapabilityProbeService() }
    single { com.example.data.security.KeyPoolManager(get(), get()) }
    single<ProviderRepository> { ProviderRepositoryImpl(get(), get(), get(), get(), get(), get(), get()) }
    single<OrganizationRepository> { OrganizationRepositoryImpl(get(), get(), get()) }
    single<ProjectRepository> { ProjectRepositoryImpl(get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }
}

val domainModule = module {
    single { com.example.domain.usecases.ProviderRouter(get(), get(), get(), get(), get(), get()) }
    single { com.example.domain.usecases.RoutingSlashCommandHandler(get(), get(), get(), get()) }
    single { EmployeeModelResolver(get(), get(), get()) }
    single { FallbackLlmExecutor(get(), get(), get()) }
    single { WorkspaceManager(File(androidContext().filesDir, "ai_company_workspace"), get()) }
    single { KnowledgeBaseManager(get()) }
    single { FileReaders() }
    single { WebSearchTool(get(), get(), get()) }
    single { WebReaderTool(get(), get()) }
    single<com.example.data.files.FileValidator> { com.example.data.files.DefaultFileValidator(androidContext()) }
    single { com.example.data.files.PdfGenerator(androidContext()) }
    single { com.example.data.files.DocxGenerator() }
    single { com.example.data.files.XlsxGenerator() }
    single { com.example.data.files.ChartGenerator() }
    single { com.example.data.files.CsvGenerator() }
    single { com.example.data.files.MarkdownGenerator() }
    single { com.example.data.files.HtmlGenerator() }
    single { com.example.data.files.ZipBundleGenerator() }
    single { com.example.data.files.StoryboardPackageGenerator(get()) }
    single<com.example.data.files.VideoProvider> {
        com.example.data.files.HttpVideoProvider(get(), get(), get())
    }
    single<com.example.data.tools.RichFileWriteHook> {
        com.example.data.files.RichFileWriteHookImpl(
            context = androidContext(),
            workspaceManager = get(),
            fileValidator = get(),
            pdfGenerator = get(),
            docxGenerator = get(),
            xlsxGenerator = get(),
            chartGenerator = get(),
            csvGenerator = get(),
            markdownGenerator = get(),
            htmlGenerator = get(),
            zipBundleGenerator = get(),
            storyboardGenerator = get(),
            videoProvider = get()
        )
    }
    single { com.example.domain.engine.OperationEventRecorder(get()) }
    single { com.example.domain.engine.ContinuousLearningEngine(get()) }
    single { com.example.domain.engine.SkillManager(get(), get()) }
    single { com.example.domain.engine.HermesMemoryEngine(get(), get(), get()) }
    single { com.example.data.mcp.McpHttpClient(get()) }
    single { com.example.data.mcp.McpToolRegistryAdapter(get(), get(), get(), get()) }
    single {
        com.example.data.bridge.TermuxBridgeClient(androidContext(), get(), get(), get(), get()).apply {
            setInternalTerminalProvider { get<com.example.domain.engine.CommandTerminalEngine>() }
        }
    }
    single { com.example.data.bridge.TelegramGatewayClient(get(), get(), get(), get()) }
    single {
        com.example.data.bridge.TelegramInboundCoordinator(
            database = get(),
            telegramClient = get(),
            agentRuntime = get(),
            steeringController = get(),
            hookEngine = get(),
            workspaceRoot = File(androidContext().filesDir, "ai_company_workspace")
        )
    }
    single {
        val modelResolver = get<EmployeeModelResolver>()
        val fallbackExecutor = get<FallbackLlmExecutor>()
        com.example.domain.usecases.NlScheduleParser(
            triageLlm = com.example.domain.usecases.NlScheduleTriageLlm { systemPrompt, userPrompt ->
                val routes = modelResolver.resolveForContext(
                    employeeId = "emp_ceo",
                    preferUtility = true,
                    requireJson = true
                )
                if (routes.candidates.isEmpty() && routes.primary == null) {
                    null
                } else {
                    val buf = StringBuilder()
                    fallbackExecutor.execute(
                        routes = routes,
                        requestFactory = { route ->
                            com.example.domain.models.LlmRequest(
                                model = route.modelId,
                                messages = listOf(
                                    com.example.domain.models.ChatMessage(
                                        com.example.domain.models.MessageRole.SYSTEM,
                                        listOf(com.example.domain.models.Part.Text(systemPrompt))
                                    ),
                                    com.example.domain.models.ChatMessage(
                                        com.example.domain.models.MessageRole.USER,
                                        listOf(com.example.domain.models.Part.Text(userPrompt))
                                    )
                                ),
                                tools = emptyList(),
                                temperature = 0.0,
                                maxTokens = 280
                            )
                        }
                    ).collect { ev ->
                        if (ev is com.example.domain.models.StreamEvent.TextDelta) {
                            buf.append(ev.text)
                        }
                    }
                    buf.toString().takeIf { it.isNotBlank() }
                }
            }
        )
    }
    single { com.example.data.tools.DeviceFileTools(androidContext(), get()) }
    single {
        val wsRoot = File(androidContext().filesDir, "ai_company_workspace")
        com.example.domain.engine.WorkspaceCheckpointManager(wsRoot)
    }
    single {
        val wsRoot = File(androidContext().filesDir, "ai_company_workspace")
        val storage = get<com.example.data.room.dao.StorageDao>()
        val keyVault = get<KeyVault>()
        com.example.domain.engine.ExecutionBackendRouter(
            sidecar = com.example.domain.engine.TermuxHttpSidecarBackend(
                httpClient = get(),
                baseUrlProvider = {
                    storage.getSetting(com.example.domain.engine.TermuxSetupHelper.KEY_SIDECAR_URL)
                        ?.takeIf { it.isNotBlank() }
                        ?: com.example.domain.engine.TermuxSetupHelper.DEFAULT_SIDECAR_URL
                },
                bearerTokenProvider = {
                    keyVault.getKey(com.example.domain.engine.TermuxSetupHelper.KEY_SIDECAR_TOKEN_ALIAS)
                        ?.takeIf { it.isNotBlank() }
                        ?: storage.getSetting(com.example.domain.engine.TermuxSetupHelper.KEY_SIDECAR_TOKEN)
                }
            ),
            pendingIntentBackend = com.example.domain.engine.TermuxPendingIntentBackend(androidContext()),
            sandbox = com.example.domain.engine.InternalSandboxBackend(wsRoot),
            remoteSidecar = com.example.domain.engine.RemoteSidecarBackend(
                httpClient = get(),
                baseUrlProvider = {
                    storage.getSetting(com.example.domain.engine.RuntimeManager.KEY_REMOTE_URL).orEmpty()
                },
                bearerTokenProvider = {
                    keyVault.getKey(com.example.domain.engine.RuntimeManager.KEY_REMOTE_TOKEN_ALIAS)
                },
                pinnedIpProvider = {
                    storage.getSetting(com.example.domain.engine.RuntimeManager.KEY_REMOTE_PINNED_IP)
                }
            ),
            projectModeProvider = { projectId ->
                val raw = projectId?.let { storage.getSetting("${com.example.domain.engine.RuntimeManager.KEY_PROJECT_RUNTIME_PREFIX}$it") }
                    ?: storage.getSetting(com.example.domain.engine.RuntimeManager.KEY_GLOBAL_RUNTIME_MODE)
                com.example.domain.engine.RuntimeBackendMode.fromSetting(raw)
            }
        )
    }
    single {
        val wsRoot = File(androidContext().filesDir, "ai_company_workspace")
        com.example.domain.engine.RuntimeManager(
            backendRouter = get(),
            v6Dao = get(),
            storageDao = get(),
            workspaceRoot = wsRoot
        )
    }
    single { com.example.domain.engine.ResumeCoordinator(get(), get()) }
    single {
        val storage = get<com.example.data.room.dao.StorageDao>()
        com.example.data.tools.CoreV5ToolExtension(
            workspaceRoot = File(androidContext().filesDir, "ai_company_workspace"),
            backendRouter = get(),
            httpClient = get(),
            richFileHook = get(),
            safetyModeProvider = {
                com.example.domain.safety.SafetyMode.fromSetting(
                    storage.getSetting(com.example.domain.engine.AgentRuntime.KEY_SAFETY_MODE)
                )
            },
            workspaceCheckpointManager = get()
        )
    }
    single {
        RoleScopedToolExecutor(
            context = androidContext(),
            database = get(),
            workspaceManager = get(),
            knowledgeBaseManager = get(),
            fileReaders = get(),
            webSearchTool = get(),
            webReaderTool = get(),
            richFileHook = get(),
            deviceFileTools = get(),
            operationRecorder = get()
        ).apply {
            registerExtension(get<com.example.data.tools.CoreV5ToolExtension>())
            registerExtension(
                com.example.data.tools.BrowserAndMediaToolExtension(
                    context = androidContext(),
                    workspaceRoot = File(androidContext().filesDir, "ai_company_workspace"),
                    storageDao = get(),
                    hermesDao = get(),
                    httpClient = get(),
                    richFileHook = get()
                )
            )
            registerExtension(
                com.example.data.tools.ParitySuiteToolExtension(
                    context = androidContext(),
                    agentV5Dao = get(),
                    notificationHelper = get(),
                    telegramGatewayClient = get()
                )
            )
            registerExtension(
                com.example.data.tools.PlanAndProjectToolExtension(
                    storageDao = get(),
                    onCreateProject = { _, requestText ->
                        get<com.example.domain.repository.ProjectRepository>()
                            .submitProjectAndRunAutonomously(requestText, "auto")
                    }
                )
            )
            registerExtension(get<com.example.domain.engine.SkillManager>())
            registerExtension(get<com.example.domain.engine.HermesMemoryEngine>())
            registerExtension(get<com.example.data.mcp.McpToolRegistryAdapter>())
            registerExtension(get<com.example.data.bridge.TermuxBridgeClient>())
        }
    }
    single<AgentToolExecutor> { get<RoleScopedToolExecutor>() }
    single { com.example.service.NotificationHelper(androidContext()) }
    single { FinalDeliveryCoordinator(get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }
    single { RiskBasedReviewEngine(get(), get(), get(), get(), get(), get(), get(), get(), get()) }
    single<TaskReviewHook> { get<RiskBasedReviewEngine>() }
    single { EscalationManager(get(), get()) }
    single { com.example.domain.engine.EmployeeRewardManager(get(), get()) }
    single { com.example.domain.engine.RulesManager(get(), File(androidContext().filesDir, "ai_company_workspace")) }
    single { com.example.domain.engine.HookEngine(get(), get(), get(), File(androidContext().filesDir, "ai_company_workspace")) }
    single { com.example.domain.engine.TraceRecorder(File(androidContext().filesDir, "ai_company_workspace")) }
    single { com.example.domain.eval.ModelReliabilityStore(File(androidContext().filesDir, "ai_company_workspace"), get()) }
    single { com.example.domain.learning.ReflectionService(get(), get(), get()) }
    single { com.example.data.hermes.HermesServerRegistry(get(), get(), get()) }
    single { com.example.domain.engine.RunSteeringController() }
    single {
        val wsRoot = File(androidContext().filesDir, "ai_company_workspace")
        com.example.domain.engine.AgentRuntime(
            database = get(),
            organizationRepository = get(),
            providerRepository = get(),
            modelResolver = get(),
            fallbackExecutor = get(),
            toolExecutor = get(),
            hookEngine = get(),
            rulesManager = get(),
            operationRecorder = get(),
            skillManager = get(),
            hermesMemoryEngine = get(),
            traceRecorder = get(),
            reliabilityStore = get(),
            executionBackend = get<com.example.domain.engine.ExecutionBackendRouter>().getSandbox(),
            workspaceRoot = wsRoot,
            reflectionService = get(),
            runtimeManager = get(),
            workspaceCheckpointManager = get(),
            workspaceManager = get(),
            notificationHelper = get(),
            steeringController = get()
        )
    }
    single { com.example.domain.engine.NativeEngine(get(), get()) }
    single { com.example.domain.engine.EngineCoordinator(get(), get(), get(), get(), get()) }
    single { com.example.domain.engine.SubAgentExecutor({ get<com.example.domain.engine.AgentRuntime>() }, get()) }
    single {
        val storage = get<com.example.data.room.dao.StorageDao>()
        val modelResolver = get<EmployeeModelResolver>()
        val fallbackExecutor = get<FallbackLlmExecutor>()
        com.example.domain.engine.RouterV2(
            triageLlm = com.example.domain.engine.RouterTriageLlm { systemPrompt, userPrompt ->
                val routes = modelResolver.resolveForContext(
                    employeeId = "emp_ceo",
                    preferUtility = true,
                    requireJson = true
                )
                if (routes.candidates.isEmpty() && routes.primary == null) {
                    null
                } else {
                    val buf = StringBuilder()
                    fallbackExecutor.execute(
                        routes = routes,
                        requestFactory = { route ->
                            com.example.domain.models.LlmRequest(
                                model = route.modelId,
                                messages = listOf(
                                    com.example.domain.models.ChatMessage(
                                        com.example.domain.models.MessageRole.SYSTEM,
                                        listOf(com.example.domain.models.Part.Text(systemPrompt))
                                    ),
                                    com.example.domain.models.ChatMessage(
                                        com.example.domain.models.MessageRole.USER,
                                        listOf(com.example.domain.models.Part.Text(userPrompt))
                                    )
                                ),
                                tools = emptyList(),
                                temperature = 0.0,
                                maxTokens = 320
                            )
                        }
                    ).collect { ev ->
                        if (ev is com.example.domain.models.StreamEvent.TextDelta) {
                            buf.append(ev.text)
                        }
                    }
                    buf.toString().takeIf { it.isNotBlank() }
                }
            },
            lowCostModeProvider = {
                storage.getSetting(com.example.domain.engine.ContextManager.KEY_LOW_COST_MODE) == "true"
            }
        )
    }
    single {
        val wsRoot = File(androidContext().filesDir, "ai_company_workspace")
        com.example.domain.eval.EvalRunner(
            agentRuntime = get(),
            executionBackend = com.example.domain.engine.InternalSandboxBackend(wsRoot),
            workspaceRoot = wsRoot,
            reliabilityStore = get(),
            v6Dao = get()
        )
    }
    single {
        AgentTurnLoop(
            database = get(),
            organizationRepository = get(),
            providerRepository = get(),
            modelResolver = get(),
            fallbackExecutor = get(),
            toolExecutor = get(),
            skillManager = get(),
            hermesMemoryEngine = get(),
            operationRecorder = get(),
            rewardManager = get()
        )
    }
    single {
        DagScheduler(
            database = get(),
            agentTurnLoop = get(),
            escalationManager = get(),
            taskReviewHook = get(),
            providerRouter = get(),
            workspaceManager = get(),
            finalDeliveryCoordinator = get()
        )
    }
    single {
        val orgDao = get<com.example.data.room.dao.OrganizationDao>()
        com.example.domain.engine.DelegationToolExtension(
            dagSchedulerProvider = { get<DagScheduler>() },
            workspaceManager = get(),
            operationRecorder = get(),
            subAgentExecutor = get(),
            employeeLookup = { id -> orgDao.getEmployee(id) }
        )
    }
    single {
        com.example.service.AutomationScheduler(
            context = androidContext(),
            database = get(),
            organizationRepository = get(),
            agentTurnLoop = get(),
            workspaceManager = get(),
            notificationHelper = get(),
            operationRecorder = get(),
            telegramGatewayClient = get(),
            termuxBridgeClient = get()
        )
    }
    single { com.example.service.BackgroundExecutionController(androidContext(), get(), get(), get()) }
    single { com.example.domain.engine.CommandTerminalEngine(get(), get(), get(), get(), get(), get(), get()) }
    single { com.example.domain.usecases.CompanyPortabilityManager(get(), get(), get()) }
    single { CeoIntakeAgent(get(), get(), get(), get()) }
    single { CooRoutingAgent(get(), get(), get(), get()) }
    single { PmoPlanningAgent(get(), get(), get(), get()) }
    single { MeetingEngine(get(), get(), get(), get(), get(), get()) }
    single { com.example.domain.usecases.DemoProjectRunner(get(), get(), get(), get()) }
}

val viewModelModule = module {
    viewModel { MainViewModel(get()) }
    viewModel { SettingsViewModel(get(), get(), get(), get(), get(), get(), get(), get(), get(), get(), get()) }
    viewModel { PlaygroundViewModel(get(), get(), get()) }
    viewModel { CompanyViewModel(get(), get(), get()) }
    viewModel { EmployeeDmViewModel(get(), get(), get(), get(), get(), get(), get(), steeringController = get(), hookEngine = get()) }
    viewModel { CommandViewModel(get(), get(), get()) }
    viewModel { PlanReviewViewModel(get(), get()) }
    viewModel { MeetingsViewModel(get(), get(), get(), get()) }
    viewModel { com.example.ui.screens.FilesViewModel(get(), get(), get()) }
    viewModel { com.example.ui.screens.AuditLogViewModel(get()) }
    viewModel { com.example.ui.screens.RoutingViewModel(get(), get(), get(), get(), get(), get(), get()) }
    viewModel { com.example.ui.screens.OperationsViewModel(get(), get(), get(), get(), get()) }
    viewModel { com.example.ui.screens.SkillsViewModel(get()) }
    viewModel { com.example.ui.screens.LearningInboxViewModel(get(), get(), get()) }
    viewModel { com.example.ui.screens.RuntimeSetupViewModel(androidContext(), get(), get(), get(), get(), get(), get()) }
    viewModel {
        com.example.ui.screens.HermesServersViewModel(
            serverRegistry = get(),
            skillManager = get(),
            exportDir = File(androidContext().cacheDir, "hermes_exports")
        )
    }
    viewModel { com.example.ui.screens.AutomationsViewModel(get(), get(), get()) }
    viewModel { com.example.ui.screens.TerminalViewModel(get(), get(), get()) }
}

val appModules = listOf(
    databaseModule,
    securityModule,
    networkModule,
    repositoryModule,
    domainModule,
    viewModelModule
)
